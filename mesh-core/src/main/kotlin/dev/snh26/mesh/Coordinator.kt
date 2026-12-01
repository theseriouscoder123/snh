package dev.snh26.mesh

import dev.snh26.mesh.job.MeshJob
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.Heartbeat
import dev.snh26.mesh.protocol.Hello
import dev.snh26.mesh.protocol.Ping
import dev.snh26.mesh.protocol.Pong
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.protocol.TaskCancel
import dev.snh26.mesh.protocol.TaskResult
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class MeshConfig(
    val heartbeatIntervalMs: Long = 1_000,
    val suspectAfterMissed: Int = 3,
    val deadAfterMissed: Int = 5,
    /** Resend an assignment after max(this, timeoutFactor × the holder's expected time). Covers dropped messages. */
    val minTaskTimeoutMs: Long = 5_000,
    val timeoutFactor: Double = 3.0,
    /** 2 = the worker always has the next tile queued while computing, hiding transfer time. */
    val maxInFlightPerWorker: Int = 2,
    /** Tail re-execution: idle phones take a copy of the slowest in-flight task; first result wins. */
    val speculation: Boolean = true,
    /** Weight of the newest sample in each phone's moving-average task time. */
    val speedAlpha: Double = 0.3,
    val tickMs: Long = 100,
)

enum class NodeStatus { ALIVE, SUSPECT, DEAD }

/** The coordinator phone can also compute (it's a phone too). [executors] by task kind; caps.kinds should match. */
class LocalCompute(val caps: () -> Capabilities, val executors: Map<String, TaskExecutor>) {
    /** Convenience for the hash benchmark. */
    constructor(caps: Capabilities, executor: TaskExecutor) : this({ caps }, mapOf(TaskKinds.HASH to executor))
}

sealed interface CoordinatorEvent {
    val at: Long

    data class WorkerJoined(val node: NodeId, override val at: Long) : CoordinatorEvent
    data class NodeSuspect(val node: NodeId, override val at: Long) : CoordinatorEvent
    data class NodeDead(val node: NodeId, override val at: Long, val reassigned: Int, val reason: String) : CoordinatorEvent
    data class RecoveryComplete(val node: NodeId, override val at: Long) : CoordinatorEvent
    data class TaskRetried(val taskId: Int, val node: NodeId, val attempt: Int, override val at: Long) : CoordinatorEvent
    data class TaskSpeculated(val taskId: Int, val copyOn: NodeId, val original: NodeId, override val at: Long) : CoordinatorEvent
    data class DuplicateResult(val taskId: Int, val node: NodeId, override val at: Long) : CoordinatorEvent
    data class Rejected(val peer: NodeId, val reason: String, override val at: Long) : CoordinatorEvent
    data class JobCompleted(val jobId: String, override val at: Long) : CoordinatorEvent
    /** No phone in the mesh can run this kind right now; the job waits until one joins or gains the capability. */
    data class NoCapablePhone(val kind: String, override val at: Long) : CoordinatorEvent
}

/**
 * Coordinator = capability registry + scheduler + failure detector + migration + aggregator.
 * The phone that starts the job is the coordinator (no re-election yet). With [local] set it also computes.
 *
 * Scheduling (why it looks like this):
 * - Each phone's speed is learned from the compute time workers report (moving average).
 * - A task goes to the phone that would finish it EARLIEST: (tasks it already holds + 1) × its average task time.
 *   So a phone 4× slower naturally gets ~4× fewer tasks.
 * - Tail re-execution: once nothing is pending, an idle phone gets a COPY of the in-flight task expected to finish last
 *   (or one held by a SUSPECT phone). Whichever copy finishes first wins; the other is cancelled. Results are idempotent by
 *   task id, so duplicates are harmless. This stops one slow or stalled phone from holding up the whole job.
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
    private val local: LocalCompute? = null,
    private val localName: String = transport.localId.v,
    /** Called on the mesh thread for every first result: (jobId, taskId, phone name, result bytes). Drives live UI. */
    private val onTaskDone: (String, Int, String, ByteArray) -> Unit = { _, _, _, _ -> },
) {
    private class WorkerState(
        val id: NodeId,
        var name: String,
        var caps: Capabilities,
        var lastSeen: Long,
        val isLocal: Boolean = false,
    ) {
        var status = NodeStatus.ALIVE
        val inFlight = mutableSetOf<Int>()
        /** Learned compute time per task kind (moving average). Kinds differ wildly (hash tile vs ML on a photo). */
        val avgMs = mutableMapOf<String, Double>()
    }

    /** Read-only view for the UI. */
    data class WorkerInfo(
        val id: NodeId,
        val name: String,
        val status: NodeStatus,
        val inFlight: Int,
        val completed: Int,
        val caps: Capabilities,
        val isLocal: Boolean,
        val avgTaskMs: Long?,
    )

    private class Assignment(val node: NodeId, var sentAt: Long, var attempt: Int, val speculative: Boolean)

    private val workers = linkedMapOf<NodeId, WorkerState>()
    private val _events = mutableListOf<CoordinatorEvent>()
    val events: List<CoordinatorEvent> get() = _events

    private var job: MeshJob? = null
    private var done: CompletableDeferred<List<ByteArray>>? = null
    private val pending = ArrayDeque<Int>()
    private val assignments = mutableMapOf<Int, MutableList<Assignment>>() // a task can have 2 copies in flight
    private val results = mutableMapOf<Int, ByteArray>()
    private val deadAt = mutableMapOf<NodeId, Long>()
    private val recovering = mutableMapOf<NodeId, MutableSet<Int>>()
    private val completedBy = mutableMapOf<NodeId, Int>()
    private val localSlot = Mutex()

    init {
        if (local != null) workers[transport.localId] = WorkerState(transport.localId, localName, local.caps(), clock(), isLocal = true)
    }

    fun status(node: NodeId): NodeStatus? = workers[node]?.status
    val aliveWorkers: List<NodeId> get() = workers.values.filter { it.status == NodeStatus.ALIVE }.map { it.id }
    fun tasksCompletedBy(): Map<NodeId, Int> = completedBy.toMap()
    fun snapshot(): List<WorkerInfo> = workers.values.map {
        WorkerInfo(
            it.id, it.name, it.status, it.inFlight.size, completedBy[it.id] ?: 0, it.caps, it.isLocal,
            it.avgMs[kind()]?.toLong(),
        )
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

    private var lastKind = TaskKinds.HASH

    /** Hash benchmark: run the tiles across the mesh and combine them into one digest. */
    suspend fun runJob(job: TileJob): String = job.aggregate(run(job.toMeshJob()))

    /** Runs every task of [job] on capable phones; returns results in task order. */
    suspend fun run(job: MeshJob): List<ByteArray> {
        check(this.job == null) { "one job at a time" }
        this.job = job
        lastKind = job.kind
        pending.clear(); pending.addAll(job.inputs.indices)
        assignments.clear(); results.clear(); completedBy.clear(); recovering.clear()
        workers.values.forEach { it.inFlight.clear() }
        local?.let { workers[transport.localId]?.caps = it.caps() } // e.g. internet may have come or gone
        val d = CompletableDeferred<List<ByteArray>>()
        done = d
        log("MESH job_start job=${job.id} kind=${job.kind} tasks=${job.inputs.size} capable=${workers.values.count { canRun(it, job.kind) }}")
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
            is TaskAssign, is TaskCancel, is Ping -> Unit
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
        val kindsChanged = w.caps.kinds.toSet() != caps.kinds.toSet()
        w.caps = caps
        w.lastSeen = now
        if (kindsChanged) log("MESH capabilities_changed node=$from kinds=${caps.kinds.joinToString(",")}")
        if (w.status != NodeStatus.ALIVE) {
            log("MESH node_back node=$from was=${w.status}")
            w.status = NodeStatus.ALIVE
            dispatch()
        } else if (kindsChanged) {
            dispatch() // e.g. this phone just got internet: a waiting FETCH job can start now
        }
    }

    private suspend fun onResult(from: NodeId, m: TaskResult, payload: ByteArray) {
        val j = job ?: return
        if (m.jobId != j.id) return
        val now = clock()
        val w = workers[from]
        if (w != null) {
            w.inFlight -= m.taskId
            if (!w.isLocal) w.lastSeen = now
            if (m.computeMs > 0) {
                val prev = w.avgMs[j.kind]
                w.avgMs[j.kind] = if (prev == null) m.computeMs.toDouble() else prev + config.speedAlpha * (m.computeMs - prev)
            }
        }
        assignments[m.taskId]?.removeAll { it.node == from }
        if (m.taskId in results) {
            // Idempotent by taskId: a retried, migrated or speculative copy may finish twice; keep the first answer.
            record(CoordinatorEvent.DuplicateResult(m.taskId, from, now))
            dispatch()
            return
        }
        results[m.taskId] = payload
        completedBy[from] = (completedBy[from] ?: 0) + 1
        onTaskDone(j.id, m.taskId, nameOf(from), payload)
        // Any other copy of this task is now wasted work: cancel it.
        assignments.remove(m.taskId)?.forEach { other ->
            workers[other.node]?.inFlight?.remove(m.taskId)
            if (workers[other.node]?.isLocal == false) send(other.node, Frame(TaskCancel(j.id, m.taskId)))
        }
        pending.remove(m.taskId) // it may have been re-queued after a node was wrongly declared dead

        for ((node, tasks) in recovering.entries.toList()) {
            if (tasks.remove(m.taskId) && tasks.isEmpty()) {
                recovering.remove(node)
                record(CoordinatorEvent.RecoveryComplete(node, now))
                bench("recovery_ms", now - deadAt.getValue(node), "node=$node")
            }
        }

        if (results.size == j.inputs.size) {
            record(CoordinatorEvent.JobCompleted(j.id, now))
            log("MESH job_done job=${j.id} by=${completedBy.entries.joinToString(",") { "${nameOf(it.key)}:${it.value}" }}")
            done?.complete(j.inputs.indices.map { results.getValue(it) })
        } else {
            dispatch()
        }
    }

    private fun kind() = job?.kind ?: lastKind

    /** Median task time (this kind) across phones we've measured; a reasonable guess for a phone not measured yet. */
    private fun fallbackMs(): Double {
        val known = workers.values.mapNotNull { it.avgMs[kind()] }.sorted()
        return if (known.isEmpty()) 1_000.0 else known[known.size / 2]
    }

    private fun estimateMs(w: WorkerState) = w.avgMs[kind()] ?: fallbackMs()

    /** Capability negotiation: a phone only gets tasks of kinds it currently advertises. */
    private fun canRun(w: WorkerState, kind: String) = w.status == NodeStatus.ALIVE && kind in w.caps.kinds

    private fun canTakeWork(w: WorkerState) = canRun(w, kind()) && w.inFlight.size < config.maxInFlightPerWorker

    /** Earliest-estimated-finish scheduling, then tail re-execution once the queue is empty. */
    private var warnedNoCapable = false

    private suspend fun dispatch() {
        val j = job ?: return
        if (pending.isNotEmpty() && workers.values.none { canRun(it, j.kind) }) {
            if (!warnedNoCapable) {
                warnedNoCapable = true
                record(CoordinatorEvent.NoCapablePhone(j.kind, clock()))
                log("MESH no_capable_phone kind=${j.kind}")
            }
            return
        }
        warnedNoCapable = false
        while (pending.isNotEmpty()) {
            val w = workers.values.filter(::canTakeWork).minByOrNull { (it.inFlight.size + 1) * estimateMs(it) } ?: break
            assign(w, j, pending.removeFirst(), speculative = false)
        }
        if (pending.isEmpty() && config.speculation) speculate(j)
    }

    private suspend fun speculate(j: MeshJob) {
        val now = clock()
        while (true) {
            val idle = workers.values.filter { canRun(it, j.kind) && it.inFlight.isEmpty() }
                .minByOrNull(::estimateMs) ?: return
            // Candidates: tasks with exactly one copy in flight, held by someone else.
            val best = assignments.entries
                .filter { (id, copies) -> id !in results && copies.size == 1 && copies[0].node != idle.id }
                .map { (id, copies) ->
                    val holder = workers.getValue(copies[0].node)
                    // Time until the holder is expected to finish it. A SUSPECT holder may never finish.
                    val remaining = if (holder.status != NodeStatus.ALIVE) Double.MAX_VALUE
                    else holder.inFlight.size * estimateMs(holder) - (now - copies[0].sentAt)
                    Triple(id, holder, remaining)
                }
                .maxByOrNull { it.third } ?: return
            // Only worth it if the idle phone would likely finish first.
            if (best.third <= estimateMs(idle)) return
            record(CoordinatorEvent.TaskSpeculated(best.first, idle.id, best.second.id, now))
            assign(idle, j, best.first, speculative = true)
        }
    }

    private suspend fun assign(w: WorkerState, j: MeshJob, taskId: Int, speculative: Boolean) {
        assignments.getOrPut(taskId) { mutableListOf() } += Assignment(w.id, clock(), 1, speculative)
        w.inFlight += taskId
        if (w.isLocal) runLocally(j, taskId) else sendAssign(w.id, j, taskId, 1)
    }

    /** The coordinator's own compute slot: same rules as a worker (one task at a time, skip if already done). */
    private fun runLocally(j: MeshJob, taskId: Int) {
        val compute = local ?: return
        val executor = compute.executors[j.kind] ?: return
        scope.launch {
            val out = localSlot.withLock {
                if (job?.id != j.id || taskId in results) return@withLock null
                val t0 = clock()
                executor.execute(j.inputs[taskId]) to (clock() - t0)
            }
            if (out == null) {
                workers[transport.localId]?.inFlight?.remove(taskId)
                assignments[taskId]?.removeAll { it.node == transport.localId }
                return@launch
            }
            onResult(transport.localId, TaskResult(j.id, taskId, out.second), out.first)
        }
    }

    private suspend fun tick() {
        val now = clock()
        // The coordinator's own phone has no heartbeat, so re-read its capabilities here (e.g. it just got internet).
        if (local != null) workers[transport.localId]?.let { me ->
            val caps = local.caps()
            val changed = caps.kinds.toSet() != me.caps.kinds.toSet()
            me.caps = caps
            if (changed) {
                log("MESH capabilities_changed node=${me.id} kinds=${caps.kinds.joinToString(",")}")
                dispatch()
            }
        }
        for (w in workers.values.toList()) {
            if (w.status == NodeStatus.DEAD || w.isLocal) continue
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
        for ((taskId, copies) in assignments.entries.toList()) {
            for (a in copies.toList()) {
                val holder = workers[a.node] ?: continue
                if (holder.isLocal || holder.status != NodeStatus.ALIVE) continue
                // Adaptive timeout: a slow phone legitimately takes longer, a fast one shouldn't wait 5 s for a lost message.
                val timeout = maxOf(config.minTaskTimeoutMs.toDouble(), config.timeoutFactor * estimateMs(holder) * maxOf(1, holder.inFlight.size))
                if (now - a.sentAt >= timeout) {
                    a.attempt++
                    a.sentAt = now
                    record(CoordinatorEvent.TaskRetried(taskId, a.node, a.attempt, now))
                    sendAssign(a.node, j, taskId, a.attempt)
                }
            }
        }
        if (pending.isEmpty() && config.speculation) speculate(j) // a phone may just have become SUSPECT
    }

    /** Migration: a dead node's unfinished tasks go back to the FRONT of the queue, unless another copy is still running. */
    private suspend fun markDead(id: NodeId, reason: String) {
        val w = workers[id] ?: return
        if (w.status == NodeStatus.DEAD || w.isLocal) return
        val now = clock()
        w.status = NodeStatus.DEAD
        deadAt[id] = now
        val orphaned = w.inFlight.toList()
        w.inFlight.clear()
        val requeue = orphaned.filter { taskId ->
            val copies = assignments[taskId]
            copies?.removeAll { it.node == id }
            copies.isNullOrEmpty() && taskId !in results
        }
        requeue.forEach { assignments.remove(it) }
        requeue.asReversed().forEach { pending.addFirst(it) }
        val unfinished = orphaned.filter { it !in results }
        if (unfinished.isNotEmpty() && job != null) recovering[id] = unfinished.toMutableSet()
        record(CoordinatorEvent.NodeDead(id, now, orphaned.size, reason))
        log("MESH node_dead node=$id reason=$reason reassigned=${orphaned.size}")
        bench("detect_since_last_seen_ms", now - w.lastSeen, "node=$id")
        dispatch()
    }

    private suspend fun sendAssign(node: NodeId, j: MeshJob, taskId: Int, attempt: Int) =
        send(node, Frame(TaskAssign(j.id, taskId, attempt, j.kind), j.inputs[taskId]))

    private suspend fun send(node: NodeId, frame: Frame) = transport.send(node, codec.encode(frame))

    private fun record(e: CoordinatorEvent) {
        _events += e
    }

    private fun bench(metric: String, value: Long, extra: String) =
        log("BENCH spike=mesh env=$env metric=$metric value=$value $extra")
}
