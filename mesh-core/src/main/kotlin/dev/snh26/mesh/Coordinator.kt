package dev.snh26.mesh

import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.Heartbeat
import dev.snh26.mesh.protocol.Hello
import dev.snh26.mesh.protocol.Ping
import dev.snh26.mesh.protocol.Pong
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.protocol.TaskResult
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class MeshConfig(
    val heartbeatIntervalMs: Long = 1_000,
    val suspectAfterMissed: Int = 3,
    val deadAfterMissed: Int = 5,
    /** Resend an assignment if no result arrives in this time (covers dropped messages). */
    val taskTimeoutMs: Long = 5_000,
    /** 2 = the worker always has the next tile queued while computing, hiding transfer time. */
    val maxInFlightPerWorker: Int = 2,
    val tickMs: Long = 100,
)

enum class NodeStatus { ALIVE, SUSPECT, DEAD }

sealed interface CoordinatorEvent {
    val at: Long

    data class WorkerJoined(val node: NodeId, override val at: Long) : CoordinatorEvent
    data class NodeSuspect(val node: NodeId, override val at: Long) : CoordinatorEvent
    data class NodeDead(val node: NodeId, override val at: Long, val reassigned: Int, val reason: String) : CoordinatorEvent
    data class RecoveryComplete(val node: NodeId, override val at: Long) : CoordinatorEvent
    data class TaskRetried(val taskId: Int, val node: NodeId, val attempt: Int, override val at: Long) : CoordinatorEvent
    data class DuplicateResult(val taskId: Int, val node: NodeId, override val at: Long) : CoordinatorEvent
    data class Rejected(val peer: NodeId, val reason: String, override val at: Long) : CoordinatorEvent
    data class JobCompleted(val jobId: String, override val at: Long) : CoordinatorEvent
}

/**
 * Coordinator = capability registry + scheduler + failure detector + migration + aggregator.
 * The phone that starts the job is the coordinator (simplest rule; no re-election in the spike).
 *
 * Threading: all state is plain mutable maps, so [scope] MUST be single-threaded
 * (test dispatcher, or Dispatchers.Default.limitedParallelism(1) on Android), and [runJob] must be called on it.
 */
class Coordinator(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val codec: FrameCodec,
    private val config: MeshConfig = MeshConfig(),
    private val clock: () -> Long,
    private val env: String,
    private val log: (String) -> Unit = {},
) {
    private class WorkerState(val id: NodeId, var name: String, var caps: Capabilities, var lastSeen: Long) {
        var status = NodeStatus.ALIVE
        val inFlight = mutableSetOf<Int>()
    }

    /** Read-only view for the UI. */
    data class WorkerInfo(val id: NodeId, val name: String, val status: NodeStatus, val inFlight: Int, val completed: Int, val caps: Capabilities)

    private class Assignment(val node: NodeId, var sentAt: Long, var attempt: Int)

    private val workers = linkedMapOf<NodeId, WorkerState>()
    private val _events = mutableListOf<CoordinatorEvent>()
    val events: List<CoordinatorEvent> get() = _events

    private var job: TileJob? = null
    private var done: CompletableDeferred<String>? = null
    private val pending = ArrayDeque<Int>()
    private val assignments = mutableMapOf<Int, Assignment>()
    private val results = mutableMapOf<Int, ByteArray>()
    private val deadAt = mutableMapOf<NodeId, Long>()
    private val recovering = mutableMapOf<NodeId, MutableSet<Int>>()
    private val completedBy = mutableMapOf<NodeId, Int>()

    fun status(node: NodeId): NodeStatus? = workers[node]?.status
    val aliveWorkers: List<NodeId> get() = workers.values.filter { it.status == NodeStatus.ALIVE }.map { it.id }
    fun tasksCompletedBy(): Map<NodeId, Int> = completedBy.toMap()
    fun snapshot(): List<WorkerInfo> = workers.values.map {
        WorkerInfo(it.id, it.name, it.status, it.inFlight.size, completedBy[it.id] ?: 0, it.caps)
    }
    fun nameOf(node: NodeId): String = workers[node]?.name ?: node.v

    private val pings = mutableMapOf<Long, CompletableDeferred<Unit>>()
    private var pingSeq = 0L

    /** Round trip in ms (clock units), or null on timeout. [payloadBytes] travels coordinator -> worker only. */
    suspend fun ping(node: NodeId, payloadBytes: Int = 0, timeoutMs: Long = 5_000): Long? {
        val seq = pingSeq++
        val d = CompletableDeferred<Unit>()
        pings[seq] = d
        val t0 = clock()
        transport.send(node, codec.encode(Frame(Ping(seq), ByteArray(payloadBytes))))
        val ok = withTimeoutOrNull(timeoutMs) { d.await() } != null
        pings.remove(seq)
        return if (ok) clock() - t0 else null
    }

    fun start() {
        scope.launch {
            transport.startAdvertising()
            transport.events.collect { onEvent(it) }
        }
        scope.launch {
            while (isActive) {
                delay(config.tickMs)
                tick()
            }
        }
    }

    suspend fun runJob(job: TileJob): String {
        check(this.job == null) { "one job at a time" }
        this.job = job
        pending.clear(); pending.addAll(job.tiles.indices)
        assignments.clear(); results.clear(); completedBy.clear()
        val d = CompletableDeferred<String>()
        done = d
        log("MESH job_start job=${job.id} tasks=${job.tiles.size} workers=${aliveWorkers.size}")
        dispatch()
        return try {
            d.await()
        } finally {
            this.job = null
        }
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            is TransportEvent.Disconnected -> markDead(e.peer, "disconnected")
            is TransportEvent.PeerLost -> markDead(e.peer, "lost")
            is TransportEvent.Message -> onMessage(e.from, e.bytes)
            else -> Unit // Connected / PeerFound: wait for the authenticated Hello before trusting the peer
        }
    }

    private suspend fun onMessage(from: NodeId, bytes: ByteArray) {
        val frame = try {
            codec.decode(bytes)
        } catch (ex: Exception) { // SecurityException for bad MAC, SerializationException for garbage
            record(CoordinatorEvent.Rejected(from, ex.message ?: ex.javaClass.simpleName, clock()))
            log("MESH reject peer=$from reason=${ex.message}")
            return
        }
        when (val m = frame.message) {
            is Hello -> register(from, m.caps, m.node)
            is Heartbeat -> register(from, m.caps, null)
            is TaskResult -> onResult(from, m, frame.payload)
            is Pong -> pings[m.seq]?.complete(Unit)
            is TaskAssign, is Ping -> Unit // coordinators don't take work in the spike
        }
    }

    private suspend fun register(from: NodeId, caps: Capabilities, name: String?) {
        val now = clock()
        val w = workers[from]
        if (w == null) {
            // A rejoining phone may come back under a new endpoint id: drop its old DEAD entry (same name).
            if (name != null) workers.values.removeAll { it.name == name && it.status == NodeStatus.DEAD }
            workers[from] = WorkerState(from, name ?: from.v, caps, now)
            record(CoordinatorEvent.WorkerJoined(from, now))
            log("MESH worker_joined node=$from name=${name ?: "?"} cores=${caps.cpuCores} battery=${caps.batteryPct}")
            dispatch()
            return
        }
        if (name != null) w.name = name
        w.caps = caps
        w.lastSeen = now
        if (w.status != NodeStatus.ALIVE) {
            log("MESH node_back node=$from was=${w.status}")
            w.status = NodeStatus.ALIVE
            dispatch()
        }
    }

    private suspend fun onResult(from: NodeId, m: TaskResult, payload: ByteArray) {
        val j = job ?: return
        if (m.jobId != j.id) return
        val now = clock()
        workers[from]?.let { it.inFlight -= m.taskId; it.lastSeen = now }
        if (m.taskId in results) {
            // Idempotent by taskId: a retried or migrated task may finish twice; keep the first answer.
            record(CoordinatorEvent.DuplicateResult(m.taskId, from, now))
            return
        }
        results[m.taskId] = payload
        completedBy[from] = (completedBy[from] ?: 0) + 1
        assignments.remove(m.taskId)?.let { if (it.node != from) workers[it.node]?.inFlight?.remove(m.taskId) }
        pending.remove(m.taskId) // it may have been re-queued after a node was wrongly declared dead

        for ((node, tasks) in recovering.entries.toList()) {
            if (tasks.remove(m.taskId) && tasks.isEmpty()) {
                recovering.remove(node)
                record(CoordinatorEvent.RecoveryComplete(node, now))
                bench("recovery_ms", now - deadAt.getValue(node), "node=$node")
            }
        }

        if (results.size == j.tiles.size) {
            record(CoordinatorEvent.JobCompleted(j.id, now))
            log("MESH job_done job=${j.id} by=${completedBy.entries.joinToString(",") { "${it.key}:${it.value}" }}")
            done?.complete(j.aggregate(j.tiles.indices.map { results.getValue(it) }))
        } else {
            dispatch()
        }
    }

    /**
     * Scheduler: give the next pending task to the ALIVE worker with the lowest load per CPU core.
     * SUSPECT workers get nothing new but keep what they have (they may just be slow).
     */
    private suspend fun dispatch() {
        val j = job ?: return
        while (pending.isNotEmpty()) {
            val w = workers.values
                .filter { it.status == NodeStatus.ALIVE && it.inFlight.size < config.maxInFlightPerWorker }
                .minByOrNull { (it.inFlight.size + 1).toDouble() / it.caps.cpuCores.coerceAtLeast(1) }
                ?: return
            val taskId = pending.removeFirst()
            assignments[taskId] = Assignment(w.id, clock(), 1)
            w.inFlight += taskId
            sendAssign(w.id, j, taskId, 1)
        }
    }

    private suspend fun tick() {
        val now = clock()
        for (w in workers.values.toList()) {
            if (w.status == NodeStatus.DEAD) continue
            val missed = (now - w.lastSeen) / config.heartbeatIntervalMs
            if (missed >= config.deadAfterMissed) {
                markDead(w.id, "missed_heartbeats=$missed")
            } else if (missed >= config.suspectAfterMissed && w.status == NodeStatus.ALIVE) {
                w.status = NodeStatus.SUSPECT
                record(CoordinatorEvent.NodeSuspect(w.id, now))
                log("MESH node_suspect node=${w.id} missed=$missed")
            }
        }
        val j = job ?: return
        for ((taskId, a) in assignments.entries.toList()) {
            if (now - a.sentAt >= config.taskTimeoutMs && workers[a.node]?.status == NodeStatus.ALIVE) {
                a.attempt++
                a.sentAt = now
                record(CoordinatorEvent.TaskRetried(taskId, a.node, a.attempt, now))
                sendAssign(a.node, j, taskId, a.attempt)
            }
        }
    }

    /** Migration: a dead node's unfinished tasks go back to the FRONT of the queue and are rescheduled at once. */
    private suspend fun markDead(id: NodeId, reason: String) {
        val w = workers[id] ?: return
        if (w.status == NodeStatus.DEAD) return
        val now = clock()
        w.status = NodeStatus.DEAD
        deadAt[id] = now
        val orphaned = w.inFlight.toList()
        w.inFlight.clear()
        orphaned.forEach { assignments.remove(it) }
        orphaned.asReversed().forEach { pending.addFirst(it) }
        if (orphaned.isNotEmpty()) recovering[id] = orphaned.toMutableSet()
        record(CoordinatorEvent.NodeDead(id, now, orphaned.size, reason))
        log("MESH node_dead node=$id reason=$reason reassigned=${orphaned.size}")
        bench("detect_since_last_seen_ms", now - w.lastSeen, "node=$id")
        dispatch()
    }

    private suspend fun sendAssign(node: NodeId, j: TileJob, taskId: Int, attempt: Int) {
        transport.send(node, codec.encode(Frame(TaskAssign(j.id, taskId, attempt), j.tiles[taskId])))
    }

    private fun record(e: CoordinatorEvent) {
        _events += e
    }

    private fun bench(metric: String, value: Long, extra: String) =
        log("BENCH spike=mesh env=$env metric=$metric value=$value $extra")
}
