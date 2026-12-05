package dev.snh26.mesh

import dev.snh26.mesh.job.MeshJob
import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Blobs
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.Denied
import dev.snh26.mesh.protocol.MeshClosed
import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.Heartbeat
import dev.snh26.mesh.protocol.Hello
import dev.snh26.mesh.protocol.HopCarry
import dev.snh26.mesh.protocol.ItemResult
import dev.snh26.mesh.protocol.JobDone
import dev.snh26.mesh.protocol.JobFinished
import dev.snh26.mesh.protocol.Ping
import dev.snh26.mesh.protocol.Pong
import dev.snh26.mesh.protocol.Roster
import dev.snh26.mesh.protocol.SubmitJob
import dev.snh26.mesh.protocol.TaskResult
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.protocol.TaskCancel
import dev.snh26.mesh.protocol.TaskFailed
import dev.snh26.mesh.protocol.PluginOffer
import dev.snh26.mesh.protocol.RelayBoard
import dev.snh26.mesh.protocol.RelayDone
import dev.snh26.mesh.protocol.RelayPost
import dev.snh26.mesh.protocol.RelaySend
import dev.snh26.mesh.protocol.Welcome
import dev.snh26.mesh.relay.Outbox
import dev.snh26.mesh.relay.RelayMessage
import dev.snh26.mesh.relay.RelayPosition
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.security.Role
import dev.snh26.mesh.security.SecureLink
import dev.snh26.mesh.security.Wire
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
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
    /** A phone with the right pairing code still waits until the coordinator's user taps Approve. */
    val requireApproval: Boolean = false,
    /**
     * Fewer false "dead" calls on jittery links: a phone is suspected only after 2x the longest heartbeat gap it showed
     * recently (a slowly decaying peak), never below the fixed thresholds above and never later than [maxDeadAfterMs]
     * for DEAD. A steady link keeps the fixed 3 s / 5 s, so detection there is as fast as before.
     */
    val adaptiveFailureDetector: Boolean = true,
    val maxDeadAfterMs: Long = 10_000,
    /**
     * Feature #3: if the coordinator disappears, the first phone in line takes over at once; each later phone waits this
     * much longer per place in line (in case the ones before it are gone too) before taking over itself.
     */
    val takeoverStepMs: Long = 6_000,
    /** Before taking over, keep looking for the old coordinator this long: a dropped link alone isn't a dead coordinator. */
    val takeoverGraceMs: Long = 3_000,
    /**
     * A task that fails (throws) on this many different phones fails the whole job: then it's the code or the input,
     * not the phone (e.g. a plugin that loops forever). Before that, it is retried on another phone.
     */
    val maxTaskFailures: Int = 2,
    /**
     * Multi-hop: an extended-range session. Every phone also advertises as a relay and links to relays it can hear, so
     * phones out of the coordinator's range still get group chat, files and SOS through phones in between (see
     * dev.snh26.mesh.hop). Work stays on the coordinator's links.
     */
    val extendedRange: Boolean = false,
)

/** The job stopped because a task kept failing (see MeshConfig.maxTaskFailures). */
class JobFailedException(message: String) : Exception(message)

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
    /** A phone with the right pairing code asks to join; the user compares [verifyCode] on both screens. */
    data class JoinRequested(val node: NodeId, val name: String, val verifyCode: String, override val at: Long) : CoordinatorEvent
    data class JoinDenied(val node: NodeId, override val at: Long) : CoordinatorEvent
    /** A pipeline stage was pinned to a phone that died: it now runs on any capable phone so the pipeline keeps going. */
    data class PinFallback(val kind: String, val pinTo: String, override val at: Long) : CoordinatorEvent
    /** A task threw on [node] (e.g. a plugin crashed or timed out). */
    data class TaskFailed(val taskId: Int, val kind: String, val node: NodeId, val error: String, override val at: Long) : CoordinatorEvent
    data class JobFailed(val jobId: String, val reason: String, override val at: Long) : CoordinatorEvent
    data class Banned(val node: NodeId, val name: String, override val at: Long) : CoordinatorEvent
    /** A phone paused or resumed sharing (its owner's trust settings, feature #9). [reason] null = resumed. */
    data class Paused(val name: String, val reason: String?, override val at: Long) : CoordinatorEvent
}

/**
 * Reported for every finished stage of every item, on the mesh thread. Drives the live UI (task chart, tiles).
 * For a plain one-stage job, [item] is the task index and [isFinal] is always true.
 */
class StageDone(
    val jobId: String,
    val item: Int,
    val stage: Int,
    val kind: String,
    val phone: String,
    val output: ByteArray,
    val computeMs: Long,
    val isFinal: Boolean,
    val at: Long,
    /** Feature #8: when the winning copy was first sent (null = the result came without an assignment, e.g. handed over). */
    val sentAt: Long? = null,
    /** When the job started: the task chart's zero. */
    val jobStartedAt: Long = 0,
    /** Why this phone got the task (null when [sentAt] is null). */
    val why: Why? = null,
) {
    /** The same, as sent to a phone that submitted the job (times relative to the job's start). */
    fun toItemResult(jobId: String, item: Int) = ItemResult(
        jobId, item, phone, computeMs, startMs = sentAt?.let { it - jobStartedAt } ?: -1, endMs = at - jobStartedAt, why = why,
    )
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
    private val secret: MeshSecret,
    private val config: MeshConfig = MeshConfig(),
    private val clock: () -> Long,
    private val env: String,
    private val log: (String) -> Unit = {},
    private val local: LocalCompute? = null,
    private val localName: String = transport.localId.v,
    /** Called on the mesh thread for every finished stage of every item (first result only). Drives live UI. */
    private val onTaskDone: (StageDone) -> Unit = {},
    /** Feature #3: 1 for a fresh mesh; a coordinator that took over after a failure has the old term + 1. */
    val term: Int = 1,
    /** Phones admitted by the previous coordinator (from its roster): let back in without another approval tap. */
    preApproved: Set<String> = emptySet(),
    /** Feature #9: phones the user removed (from the previous coordinator's roster): never let back in. */
    preBanned: Set<String> = emptySet(),
    /** Feature #10: sends a Relay message as an SMS from THIS phone; returns null if sent, else the reason it wasn't. */
    private val localSms: (suspend (RelayMessage) -> String?)? = null,
    /** Initial approval setting; a coordinator that took over gets the old one's (from the roster). */
    requireApproval: Boolean = config.requireApproval,
) {
    /** New phones wait for the user's Approve tap. The user can switch this during the session (setRequireApproval). */
    var requireApproval: Boolean = requireApproval
        private set

    /**
     * The user switched approval on or off mid-session. Off admits the phones already waiting: they have the pairing
     * code, which is exactly what "no approval" lets in. Phones already admitted are never affected.
     */
    suspend fun setRequireApproval(on: Boolean) {
        if (on == requireApproval) return
        requireApproval = on
        log("MESH approval_changed on=$on waiting=${pendingJoins.size}")
        if (!on) pendingJoins.keys.toList().forEach { approve(it) }
        lastRosterAt = -1L // tell the successors now
    }

    /**
     * The user closed the mesh for everyone: every phone (admitted or waiting) is told, so it stops and deletes what it
     * holds instead of taking over. The host stops the transport shortly after, once the message had time to go out.
     */
    suspend fun closeMesh() {
        log("MESH mesh_closed phones=${workers.values.count { !it.isLocal }} waiting=${pendingJoins.size}")
        val to = workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD }.map { it.id } + pendingJoins.keys
        to.forEach { send(it, Frame(MeshClosed)) }
    }

    private class WorkerState(
        val id: NodeId,
        var name: String,
        var caps: Capabilities,
        var lastSeen: Long,
        val isLocal: Boolean = false,
    ) {
        var status = NodeStatus.ALIVE
        val inFlight = mutableSetOf<Int>()
        /** Heartbeat arrival statistics for the adaptive failure detector (EWMA of gap and its deviation). */
        var lastHeartbeat = -1L
        /** Longest recent gap between heartbeats; decays 2% per heartbeat (about half after 35 beats). */
        var peakGapMs = 0.0
        /** Learned compute time per task kind (moving average). Kinds differ wildly (hash tile vs ML on a photo). */
        val avgMs = mutableMapOf<String, Double>()
        /** Kind of the task it finished most recently (the UI shows that kind's average). */
        var lastKind: String? = null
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

    private class Assignment(val node: NodeId, var sentAt: Long, var attempt: Int, val speculative: Boolean, val why: Why) {
        /** [sentAt] moves on every resend; this doesn't (the task chart's bar starts here). */
        val firstSentAt = sentAt
    }

    private val workers = linkedMapOf<NodeId, WorkerState>()
    private val _events = mutableListOf<CoordinatorEvent>()
    val events: List<CoordinatorEvent> get() = _events

    /**
     * The job being run: a pipeline of [stages] that items flow through. A plain job is a one-stage pipeline.
     * Task id = item × stages + stage, so for a one-stage job the task id is simply the item index.
     */
    internal class RunningJob(
        val id: String,
        val stages: List<Stage>,
        /** (item, output, name of the phone that computed the last stage). */
        val onItemDone: (Int, ByteArray, String) -> Unit,
        val onStage: suspend (StageDone) -> Unit = {},
        /**
         * Feature #3: the job's own number for each item, when only some items are run (a job resubmitted after a
         * failover). Task ids use these numbers, so a worker still holding a result from the old coordinator recognises
         * the task and answers from its cache. Null = items are numbered 0, 1, 2...
         */
        val itemIds: List<Int>? = null,
    ) {
        /** Input of every task not finished yet (dropped once it finishes: data minimisation). */
        val inputs = mutableMapOf<Int, ByteArray>()
        val done = mutableSetOf<Int>()
        val finals = mutableMapOf<Int, ByteArray>()
        var items = 0
        var closed = false
        val finished = CompletableDeferred<Unit>()
        var startedAt = 0L
        val pinFallbackReported = mutableSetOf<Int>()
        /** Survey jobs: item -> the ONE phone (node id) that must answer it. Never moved to another phone. */
        val itemPins = mutableMapOf<Int, String>()

        private val localOf = itemIds?.withIndex()?.associate { it.value to it.index }
        fun taskId(item: Int, stage: Int) = (itemIds?.get(item) ?: item) * stages.size + stage
        /** Local item index of a task (-1 if the task isn't part of this run). */
        fun itemOf(task: Int) = (task / stages.size).let { n -> if (localOf == null) n else localOf[n] ?: -1 }
        fun stageOf(task: Int) = task % stages.size
        fun stage(task: Int) = stages[stageOf(task)]
        fun kindOf(task: Int) = stage(task).kind
        val complete get() = closed && finals.size == items
    }

    private var job: RunningJob? = null
    private val pending = ArrayDeque<Int>()
    private val assignments = mutableMapOf<Int, MutableList<Assignment>>() // a task can have 2 copies in flight
    private val deadAt = mutableMapOf<NodeId, Long>()
    private val recovering = mutableMapOf<NodeId, MutableSet<Int>>()
    private val completedBy = mutableMapOf<NodeId, Int>()
    private val localSlot = Mutex()
    /** Task -> phones it failed on (this job). Retries prefer other phones; see MeshConfig.maxTaskFailures. */
    private val failedOn = mutableMapOf<Int, MutableSet<NodeId>>()

    /** Feature #5: a worker shared a plugin package (passed on to the other phones automatically; the host asks its user). */
    var onPluginOffer: (pkg: ByteArray, sharedBy: String) -> Unit = { _, _ -> }

    // ---- Security state ----
    /** Fresh random salt per session: the session key differs every time, even with the same pairing code. */
    private val sessionSalt = MeshSecret.randomBytes(MeshSecret.NONCE_LEN)
    private val sessionKey = secret.sessionKey(sessionSalt)

    /** One per connected phone. [link] is null until its JOIN arrives. */
    private class PeerLink(val nonce: ByteArray, var offeredAt: Long, val since: Long) {
        var link: SecureLink? = null
        /** Wrong pairing code or denied: ignore it until the (delayed) disconnect lands. */
        var closing = false
    }
    private val links = mutableMapOf<NodeId, PeerLink>()

    /** Authenticated phones waiting for the user's Approve / Deny. */
    data class PendingJoin(val id: NodeId, val name: String, val verifyCode: String, val caps: Capabilities)
    private val pendingJoins = linkedMapOf<NodeId, PendingJoin>()
    /** Names approved this session: a phone that drops off and reconnects is re-admitted without another tap. */
    private val approvedNames = preApproved.toMutableSet()
    /** Feature #9: names removed by the user this session (passed on in the roster, so failover keeps them out). */
    private val banned = preBanned.toMutableSet()
    val bannedNames: Set<String> get() = banned

    fun pendingJoins(): List<PendingJoin> = pendingJoins.values.toList()

    init {
        if (local != null) workers[transport.localId] = WorkerState(transport.localId, localName, local.caps(), clock(), isLocal = true)
    }

    fun status(node: NodeId): NodeStatus? = workers[node]?.status
    val aliveWorkers: List<NodeId> get() = workers.values.filter { it.status == NodeStatus.ALIVE }.map { it.id }
    fun tasksCompletedBy(): Map<NodeId, Int> = completedBy.toMap()
    fun snapshot(): List<WorkerInfo> = workers.values.map {
        WorkerInfo(
            it.id, it.name, it.status, it.inFlight.size, completedBy[it.id] ?: 0, it.caps, it.isLocal,
            it.lastKind?.let { k -> it.avgMs[k]?.toLong() },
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
        send(node, Frame(Ping(seq), ByteArray(payloadBytes)))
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

    /** Hash benchmark: run the tiles across the mesh and combine them into one digest. */
    suspend fun runJob(job: TileJob): String = job.aggregate(run(job.toMeshJob()))

    /** Runs every task of [job] on capable phones; returns results in task order. (A one-stage pipeline.) */
    suspend fun run(job: MeshJob): List<ByteArray> = runPipeline(job.id, listOf(Stage(job.kind)), job.inputs)

    /** Pushes every input through [stages] and returns the final outputs in input order. */
    suspend fun runPipeline(
        id: String,
        stages: List<Stage>,
        inputs: List<ByteArray>,
        itemIds: List<Int>? = null,
        onItemDone: (item: Int, output: ByteArray, phone: String) -> Unit = { _, _, _ -> },
        /** Every finished stage, with its timing and "why this phone" (feature #8). */
        onStage: suspend (StageDone) -> Unit = {},
    ): List<ByteArray> {
        jobSlot.lock() // one job at a time; a job submitted by another phone waits its turn (released in finish)
        val j = begin(id, stages, onItemDone = onItemDone, onStage = onStage, itemIds = itemIds)
        inputs.forEach { addItem(j, it) } // all first, then one dispatch: no premature backup copies
        j.closed = true
        if (j.complete) finish(j) else dispatch()
        j.finished.await()
        return (0 until j.items).map { j.finals.getValue(it) }
    }

    /**
     * Asks every phone that can run [kind] to run it once, for itself (e.g. read its own sensors, take a photo with its
     * own camera). [inputFor] builds each phone's input from its name (null = skip that phone). Returns phone name ->
     * output, or null if that phone left before answering: its task is NOT moved to another phone, because another
     * phone's reading would be wrong. Never speculated or duplicated.
     */
    suspend fun survey(id: String, kind: String, inputFor: (String) -> ByteArray?): Map<String, ByteArray?> {
        jobSlot.lock()
        val phones = workers.values.filter { canRun(it, kind) }.mapNotNull { w -> inputFor(w.name)?.let { w to it } }
        val j = begin(id, listOf(Stage(kind, idempotent = false)), onItemDone = { _, _, _ -> })
        phones.forEach { (w, input) -> j.itemPins[addItem(j, input)] = w.id.v }
        j.closed = true
        if (j.complete) finish(j) else dispatch()
        j.finished.await()
        return phones.withIndex().associate { (i, p) -> p.first.name to j.finals.getValue(i).takeIf { it.isNotEmpty() } }
    }

    /**
     * Opens a pipeline that accepts items over time (e.g. one per spoken sentence). [onItemDone] is called on the mesh
     * thread as each item leaves the last stage. Call [PipelineStream.close] to finish, or [PipelineStream.abort] to stop.
     */
    fun openPipeline(
        id: String,
        stages: List<Stage>,
        onStage: suspend (StageDone) -> Unit = {},
        onItemDone: (Int, ByteArray) -> Unit,
    ): PipelineStream {
        check(jobSlot.tryLock()) { "the mesh is busy with another job" }
        return PipelineStream(begin(id, stages, { item, out, _ -> onItemDone(item, out) }, onStage))
    }

    /** One job at a time (locked when a job begins, unlocked when it finishes). */
    private val jobSlot = Mutex()

    /** True while a job (this phone's or one submitted by another phone) is running. */
    val isBusy: Boolean get() = jobSlot.isLocked

    inner class PipelineStream internal constructor(private val j: RunningJob) {
        val id: String get() = j.id

        /** Adds an item at stage 0; returns its item number. */
        suspend fun push(input: ByteArray): Int {
            check(!j.closed) { "stream closed" }
            val item = addItem(j, input)
            dispatch()
            return item
        }

        /** No more items: suspends until every item already pushed has finished. */
        suspend fun close() {
            if (!j.closed) {
                j.closed = true
                if (j.complete && job === j) finish(j)
            }
            j.finished.await()
        }

        /** Stop now: queued items are dropped and copies in flight are cancelled. */
        suspend fun abort() {
            if (job !== j) return
            assignments.keys.forEach { t -> assignments[t]?.forEach { a ->
                if (workers[a.node]?.isLocal == false) send(a.node, Frame(TaskCancel(j.id, t)))
            } }
            pending.clear()
            j.closed = true
            log("MESH job_aborted job=${j.id} finished=${j.finals.size}/${j.items}")
            finish(j)
        }
    }

    private fun begin(
        id: String,
        stages: List<Stage>,
        onItemDone: (Int, ByteArray, String) -> Unit,
        onStage: suspend (StageDone) -> Unit = {},
        itemIds: List<Int>? = null,
    ): RunningJob {
        check(job == null) { "one job at a time" }
        require(stages.isNotEmpty())
        val j = RunningJob(id, stages, onItemDone, onStage, itemIds)
        j.startedAt = clock()
        job = j
        pending.clear(); assignments.clear(); completedBy.clear(); recovering.clear(); warnedNoCapable.clear(); failedOn.clear()
        workers.values.forEach { it.inFlight.clear() }
        local?.let { workers[transport.localId]?.caps = it.caps() } // e.g. internet may have come or gone
        val capable = stages.joinToString(",") { st -> "${st.kind}:${workers.values.count { canRun(it, st.kind) }}" }
        log("MESH job_start job=$id stages=${stages.size} capable=$capable")
        return j
    }

    private fun addItem(j: RunningJob, input: ByteArray): Int {
        val item = j.items++
        val t = j.taskId(item, 0)
        j.inputs[t] = input
        pending.addLast(t)
        return item
    }

    private suspend fun finish(j: RunningJob) {
        val now = clock()
        record(CoordinatorEvent.JobCompleted(j.id, now))
        log("MESH job_done job=${j.id} by=${completedBy.entries.joinToString(",") { "${nameOf(it.key)}:${it.value}" }}")
        // Data minimisation: tell every worker to delete cached results of this job.
        workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD }.forEach { send(it.id, Frame(JobDone(j.id))) }
        job = null
        j.finished.complete(Unit)
        jobSlot.unlock()
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            // Start the handshake. Nothing from this peer is trusted until its encrypted Hello decrypts.
            is TransportEvent.Connected -> {
                val now = clock()
                val pl = PeerLink(MeshSecret.randomBytes(MeshSecret.NONCE_LEN), now, now)
                links[e.peer] = pl
                transport.send(e.peer, Wire.offer(sessionSalt, pl.nonce))
            }
            is TransportEvent.Disconnected -> {
                links.remove(e.peer)
                pendingJoins.remove(e.peer)
                markDead(e.peer, "disconnected")
            }
            // PeerLost only means an advertisement vanished; a live connection can outlive it. Treating it as death
            // was a source of false "dead" calls, so only Disconnected and missed heartbeats count.
            is TransportEvent.PeerLost -> Unit
            is TransportEvent.PeerFound -> Unit
            is TransportEvent.Message -> onBytes(e.from, e.bytes)
        }
    }

    private suspend fun onBytes(from: NodeId, bytes: ByteArray) {
        val pl = links[from]
        if (pl?.closing == true) return
        try {
            if (pl == null || bytes.isEmpty()) throw SecurityException("no handshake with this peer")
            when (bytes[0]) {
                Wire.JOIN -> onJoin(from, pl, Wire.parseJoin(bytes))
                Wire.DATA -> {
                    val l = pl.link ?: run {
                        // A heartbeat that overtook its JOIN (links may reorder). Not an attack: drop it quietly.
                        log("MESH early_frame peer=$from")
                        return
                    }
                    onFrame(from, FrameCodec.decode(l.open(Wire.body(bytes))))
                }
                else -> throw SecurityException("unexpected wire type ${bytes[0]}")
            }
        } catch (ex: SecurityException) {
            record(CoordinatorEvent.Rejected(from, ex.message ?: "security", clock()))
            log("MESH reject peer=$from reason=${ex.message}")
        }
    }

    private suspend fun onJoin(from: NodeId, pl: PeerLink, join: Wire.Join) {
        val existing = pl.link
        // A repeated JOIN (our OFFER was re-sent) carries the same worker nonce: keep the link and its replay window.
        val l = if (existing != null && existing.workerNonce.contentEquals(join.nonce)) existing
        else SecureLink(sessionKey, pl.nonce, join.nonce, Role.COORDINATOR)
        val hello = try {
            FrameCodec.decode(l.open(join.sealedHello)).message as? Hello ?: throw SecurityException("JOIN without Hello")
        } catch (ex: SecurityException) {
            if (existing == null) {
                // Can't decrypt the very first message: almost certainly a wrong pairing code. Tell it and hang up.
                record(CoordinatorEvent.Rejected(from, "wrong pairing code", clock()))
                log("MESH reject peer=$from reason=wrong_pairing_code")
                transport.send(from, Wire.reject("wrong pairing code"))
                closeLater(from, pl)
                return
            }
            throw ex
        }
        pl.link = l
        onHello(from, hello)
    }

    private suspend fun onHello(from: NodeId, m: Hello) {
        if (m.node in banned) {
            record(CoordinatorEvent.Rejected(from, "${m.node} was removed from this mesh", clock()))
            log("MESH reject peer=$from name=${m.node} reason=banned")
            send(from, Frame(Denied))
            links[from]?.let { closeLater(from, it) }
            return
        }
        // Already admitted and alive: just a repeated JOIN. A DEAD entry coming back goes through admission again.
        if (workers[from]?.status?.let { it != NodeStatus.DEAD } == true) return register(from, m.caps, m.node)
        val code = links[from]?.link?.verifyCode ?: return
        if (requireApproval && m.node !in approvedNames) {
            if (from !in pendingJoins) {
                record(CoordinatorEvent.JoinRequested(from, m.node, code, clock()))
                log("MESH join_requested node=$from name=${m.node} verify=$code")
            }
            pendingJoins[from] = PendingJoin(from, m.node, code, m.caps)
            return
        }
        admit(from, m.node, m.caps)
    }

    /** The user tapped Approve. */
    suspend fun approve(node: NodeId) {
        val p = pendingJoins.remove(node) ?: return
        log("MESH join_approved node=$node name=${p.name}")
        admit(node, p.name, p.caps)
    }

    /** The user tapped Deny: tell the phone (so it stops retrying) and disconnect it. */
    suspend fun deny(node: NodeId) {
        pendingJoins.remove(node) ?: return
        record(CoordinatorEvent.JoinDenied(node, clock()))
        log("MESH join_denied node=$node")
        send(node, Frame(Denied))
        links[node]?.let { closeLater(node, it) }
    }

    /**
     * Feature #9: the user removes a phone (admitted or waiting). It is told it was declined, its tasks move to other
     * phones, and it can't rejoin this session, not even after a failover (the ban travels in the roster).
     */
    suspend fun ban(node: NodeId) {
        val name = workers[node]?.takeIf { !it.isLocal }?.name ?: pendingJoins[node]?.name ?: return
        banned += name
        approvedNames -= name
        pendingJoins.remove(node)
        record(CoordinatorEvent.Banned(node, name, clock()))
        log("MESH banned node=$node name=$name")
        send(node, Frame(Denied))
        if (workers[node] != null) {
            markDead(node, "removed_by_user")
            workers.remove(node)
        }
        links[node]?.let { closeLater(node, it) }
    }

    /**
     * Hang up after a grace period, so the REJECT / Denied message arrives first (hanging up at once can drop it,
     * and then the phone would just retry). Meanwhile everything it sends is ignored.
     */
    private fun closeLater(peer: NodeId, pl: PeerLink) {
        pl.closing = true
        scope.launch {
            delay(2 * config.heartbeatIntervalMs)
            if (links[peer] === pl) {
                links.remove(peer)
                transport.disconnect(peer)
            }
        }
    }

    private suspend fun admit(from: NodeId, name: String, caps: Capabilities) {
        approvedNames += name
        send(from, Frame(Welcome))
        register(from, caps, name)
    }

    private suspend fun onFrame(from: NodeId, frame: Frame) {
        val w = workers[from]
        if (w == null) {
            // Authenticated but not admitted yet: only keep its pending entry fresh. It gets no work.
            val m = frame.message
            if (m is Heartbeat) pendingJoins[from]?.let { pendingJoins[from] = it.copy(caps = m.caps) }
            return
        }
        when (val m = frame.message) {
            is Hello -> register(from, m.caps, m.node)
            is Heartbeat -> {
                heartbeatArrived(w)
                register(from, m.caps, null)
                if (!m.welcomed) send(from, Frame(Welcome)) // our Welcome was lost
            }
            is TaskResult -> onResult(from, m, frame.payload)
            is SubmitJob -> runSubmitted(from, m, Blobs.decode(frame.payload))
            is TaskFailed -> if (m.jobId == job?.id) onFailed(from, m.taskId, m.error)
            // Feature #10. The authenticated sender's name, not the one in the message: a phone can't post as another.
            is RelayPost -> postRelay(m.msg.copy(from = w.name))
            is RelayDone -> relayResult(m.id, w.name, m.error)
            // Multi-hop: only from admitted phones (this branch), never from a phone still waiting for approval.
            is HopCarry -> onHop(from, w.name, frame.payload)
            is PluginOffer -> {
                // The authenticated sender's name, not the one it claims in the message.
                onPluginOffer(frame.payload, nameOf(from))
                passOnPlugin(frame.payload, nameOf(from), except = from)
            }
            is Pong -> {
                seen(w) // any authenticated frame proves the phone is alive, not just heartbeats
                pings[m.seq]?.complete(Unit)
            }
            else -> Unit
        }
    }

    /**
     * Feature #3: a job submitted by another phone. Runs when the mesh is free; each finished item goes straight back to
     * the submitter, which keeps them (so after a failover it only resends what is missing).
     */
    private fun runSubmitted(owner: NodeId, m: SubmitJob, inputs: List<ByteArray>) {
        if (inputs.size != m.items.size || m.stages.isEmpty()) return
        log("MESH job_submitted job=${m.jobId} by=${nameOf(owner)} items=${inputs.size} term=$term")
        scope.launch {
            val error = try {
                runPipeline(m.jobId, m.stages, inputs, itemIds = m.items, onStage = { d ->
                    if (d.isFinal) send(owner, Frame(d.toItemResult(m.jobId, m.items[d.item]), d.output))
                })
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            send(owner, Frame(JobFinished(m.jobId, error)))
        }
    }

    /** Feature #5: shares a plugin package from this (coordinator) phone with every admitted phone. Returns how many. */
    suspend fun sharePlugin(pkg: ByteArray): Int = passOnPlugin(pkg, localName, except = null)

    private suspend fun passOnPlugin(pkg: ByteArray, sharedBy: String, except: NodeId?): Int {
        val to = workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD && it.id != except }
        to.forEach { send(it.id, Frame(PluginOffer(sharedBy), pkg)) }
        log("MESH plugin_shared by=$sharedBy to=${to.size} bytes=${pkg.size}")
        return to.size
    }

    private var lastRosterAt = -1L

    /** Feature #3: the line of succession, sent every second to every admitted phone (also the coordinator's heartbeat). */
    private suspend fun sendRoster(now: Long) {
        if (lastRosterAt >= 0 && now - lastRosterAt < config.heartbeatIntervalMs) return
        lastRosterAt = now
        val admitted = workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD }
        val successors = Succession.order(admitted.filter { it.status == NodeStatus.ALIVE }.map {
            Succession.Candidate(it.name, it.caps.cpuCores, it.caps.ramMb, it.caps.batteryPct, it.caps.charging)
        })
        val r = Frame(Roster(term, localName, successors, banned.toList(), requireApproval))
        admitted.forEach { send(it.id, r) }
    }

    /** Liveness from a non-heartbeat frame (result, pong): refresh lastSeen and revive a SUSPECT phone. */
    private suspend fun seen(w: WorkerState) {
        w.lastSeen = clock()
        if (w.status == NodeStatus.SUSPECT) {
            w.status = NodeStatus.ALIVE
            log("MESH node_back node=${w.id} was=SUSPECT via=frame")
            dispatch()
        }
    }

    private fun heartbeatArrived(w: WorkerState) {
        val now = clock()
        if (w.lastHeartbeat >= 0) w.peakGapMs = maxOf((now - w.lastHeartbeat).toDouble(), w.peakGapMs * 0.98)
        w.lastHeartbeat = now
    }

    /** Silence (ms) after which a phone becomes SUSPECT; DEAD comes [deadMarginMs] later. */
    private fun suspectAfterMs(w: WorkerState): Long {
        val fixed = config.suspectAfterMissed * config.heartbeatIntervalMs
        if (!config.adaptiveFailureDetector) return fixed
        // A phone that recently went quiet for X ms and came back is given 2X before we even suspect it.
        val adaptive = (2 * w.peakGapMs).toLong()
        return adaptive.coerceIn(fixed, maxOf(fixed, config.maxDeadAfterMs - deadMarginMs()))
    }

    private fun deadMarginMs() = (config.deadAfterMissed - config.suspectAfterMissed) * config.heartbeatIntervalMs
    private fun deadAfterMs(w: WorkerState) = suspectAfterMs(w) + deadMarginMs()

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
        val kindsChanged = w.caps.kinds.toSet() != caps.kinds.toSet() || w.caps.paused != caps.paused
        if (w.caps.paused != caps.paused) {
            record(CoordinatorEvent.Paused(w.name, caps.paused, now))
            log("MESH paused node=$from reason=${caps.paused?.replace(' ', '_')}")
        }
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
        val t = m.taskId
        if (j.itemOf(t) !in 0 until j.items) return
        val kind = j.kindOf(t)
        val now = clock()
        val w = workers[from]
        if (w != null) {
            w.inFlight -= t
            if (!w.isLocal) seen(w)
            if (m.computeMs > 0) {
                val prev = w.avgMs[kind]
                w.avgMs[kind] = if (prev == null) m.computeMs.toDouble() else prev + config.speedAlpha * (m.computeMs - prev)
                w.lastKind = kind
            }
        }
        val mine = assignments[t]?.firstOrNull { it.node == from }
        assignments[t]?.removeAll { it.node == from }
        if (t in j.done) {
            // Idempotent by task id: a retried, migrated or backup copy may finish twice; keep the first answer.
            record(CoordinatorEvent.DuplicateResult(t, from, now))
            dispatch()
            return
        }
        j.done += t
        j.inputs.remove(t)
        completedBy[from] = (completedBy[from] ?: 0) + 1
        // Any other copy of this task is now wasted work: cancel it.
        assignments.remove(t)?.forEach { other ->
            workers[other.node]?.inFlight?.remove(t)
            if (workers[other.node]?.isLocal == false) send(other.node, Frame(TaskCancel(j.id, t)))
        }
        pending.remove(t) // it may have been re-queued after a node was wrongly declared dead

        for ((node, tasks) in recovering.entries.toList()) {
            if (tasks.remove(t) && tasks.isEmpty()) {
                recovering.remove(node)
                record(CoordinatorEvent.RecoveryComplete(node, now))
                bench("recovery_ms", now - deadAt.getValue(node), "node=$node")
            }
        }

        val item = j.itemOf(t)
        val stage = j.stageOf(t)
        val isFinal = stage == j.stages.lastIndex
        val info = StageDone(j.id, item, stage, kind, nameOf(from), payload, m.computeMs, isFinal, now, mine?.firstSentAt, j.startedAt, mine?.why)
        onTaskDone(info)
        j.onStage(info)
        if (isFinal) {
            j.finals[item] = payload
            j.onItemDone(item, payload, nameOf(from))
        } else {
            // The output of this stage is the input of the next. It goes to the FRONT of the queue: finishing items
            // already in flight keeps latency low and lets later items fill the earlier stages behind them.
            val next = j.taskId(item, stage + 1)
            j.inputs[next] = payload
            pending.addFirst(next)
        }
        if (j.complete) finish(j) else dispatch()
    }

    /** Median task time for [kind] across phones we've measured; a reasonable guess for a phone not measured yet. */
    private fun fallbackMs(kind: String): Double {
        val known = workers.values.mapNotNull { it.avgMs[kind] }.sorted()
        return if (known.isEmpty()) 1_000.0 else known[known.size / 2]
    }

    private fun estimateMs(w: WorkerState, kind: String) = w.avgMs[kind] ?: fallbackMs(kind)

    /** Capability negotiation: a phone only gets tasks of kinds it currently advertises, and none while paused (#9). */
    private fun canRun(w: WorkerState, kind: String) = w.status == NodeStatus.ALIVE && kind in w.caps.kinds && w.caps.paused == null

    /**
     * Phones allowed to run task [t]: capable ones, narrowed to the pinned phone if the stage is pinned. A pinned phone
     * that is only SUSPECT is waited for; one that is DEAD (or gone) is replaced by any capable phone.
     */
    private fun candidatesFor(j: RunningJob, t: Int): List<WorkerState> {
        val st = j.stage(t)
        j.itemPins[j.itemOf(t)]?.let { node ->
            val w = workers[NodeId(node)]
            return if (w != null && canRun(w, st.kind)) listOf(w) else emptyList()
        }
        val capable = workers.values.filter { canRun(it, st.kind) }
        val pin = st.pinTo ?: return capable
        val pinned = workers.values.lastOrNull { it.name == pin || it.id.v == pin }
        if (pinned != null && pinned.status != NodeStatus.DEAD) return if (canRun(pinned, st.kind)) listOf(pinned) else emptyList()
        if (j.pinFallbackReported.add(j.stageOf(t))) {
            record(CoordinatorEvent.PinFallback(st.kind, pin, clock()))
            log("MESH pin_fallback kind=${st.kind} pin=$pin")
        }
        return capable
    }

    private val warnedNoCapable = mutableSetOf<String>()

    /** Earliest-estimated-finish scheduling per task (each task needs its stage's ability), then tail re-execution. */
    private suspend fun dispatch() {
        val j = job ?: return
        for (t in pending.toList()) {
            val kind = j.kindOf(t)
            val candidates = candidatesFor(j, t).let { all ->
                val bad = failedOn[t] ?: return@let all
                all.filter { it.id !in bad }.ifEmpty { all } // a retry goes to another phone if there is one
            }
            val surveyPin = j.itemPins[j.itemOf(t)]
            if (surveyPin != null && workers[NodeId(surveyPin)]?.status != NodeStatus.ALIVE &&
                workers[NodeId(surveyPin)]?.status != NodeStatus.SUSPECT
            ) {
                giveUp(j, t) // that phone is gone: its answer is missing, not redone elsewhere
                if (job !== j) return
                continue
            }
            if (candidates.isEmpty()) {
                if (warnedNoCapable.add(kind) && j.stage(t).pinTo == null && surveyPin == null) {
                    record(CoordinatorEvent.NoCapablePhone(kind, clock()))
                    log("MESH no_capable_phone kind=$kind")
                }
                continue
            }
            warnedNoCapable.remove(kind)
            val w = candidates.filter { it.inFlight.size < config.maxInFlightPerWorker }
                .minByOrNull { (it.inFlight.size + 1) * estimateMs(it, kind) } ?: continue
            pending.remove(t)
            assign(w, j, t, speculative = false, why = explain(j, t, w, candidates))
        }
        if (config.speculation) speculate(j)
    }

    /** Survey item whose phone left: finishes it with an empty answer (reported as missing). Single-stage only. */
    private suspend fun giveUp(j: RunningJob, t: Int) {
        pending.remove(t)
        j.done += t
        j.inputs.remove(t)
        val item = j.itemOf(t)
        j.finals[item] = ByteArray(0)
        log("MESH survey_missing job=${j.id} item=$item node=${j.itemPins[item]}")
        j.onItemDone(item, ByteArray(0), "")
        if (j.complete) finish(j)
    }

    /**
     * An idle phone (nothing it can run is waiting) takes a COPY of the in-flight task expected to finish last, or one
     * held by a SUSPECT phone. Never for pinned or side-effect stages (no audio recorded or played twice).
     */
    private suspend fun speculate(j: RunningJob) {
        val now = clock()
        while (true) {
            val idle = workers.values.filter { w ->
                w.status == NodeStatus.ALIVE && w.inFlight.isEmpty() && pending.none { canRun(w, j.kindOf(it)) }
            }
            var best: Triple<Int, WorkerState, WorkerState>? = null
            var bestGain = 0.0
            for (copyOn in idle) {
                for ((t, copies) in assignments) {
                    val st = j.stage(t)
                    if (t in j.done || copies.size != 1 || copies[0].node == copyOn.id) continue
                    if (!st.idempotent || st.pinTo != null || j.itemOf(t) in j.itemPins || !canRun(copyOn, st.kind)) continue
                    val holder = workers.getValue(copies[0].node)
                    // Time until the holder is expected to finish it. A SUSPECT holder may never finish.
                    val remaining = if (holder.status != NodeStatus.ALIVE) Double.MAX_VALUE
                    else holder.inFlight.size * estimateMs(holder, st.kind) - (now - copies[0].sentAt)
                    // Only worth it if the idle phone would likely finish first.
                    val gain = remaining - estimateMs(copyOn, st.kind)
                    if (gain > bestGain) { bestGain = gain; best = Triple(t, holder, copyOn) }
                }
            }
            val (t, holder, copyOn) = best ?: return
            record(CoordinatorEvent.TaskSpeculated(t, copyOn.id, holder.id, now))
            val kind = j.kindOf(t)
            val reason = if (holder.status != NodeStatus.ALIVE) "Backup copy: ${holder.name} stopped responding while holding it"
            else "Backup copy: ${holder.name} was expected to finish it ${Why.ms(bestGain)} later than this phone. First result wins"
            assign(copyOn, j, t, speculative = true, why = Why(reason, options(j, t, copyOn, listOf(copyOn, holder)).map {
                if (it.phone == holder.name) it.copy(note = "already has it (the original copy)", estMs = null) else it
            }))
        }
    }

    /**
     * Feature #8: "why this phone?" for task [t] given to [chosen] out of [allowed], from the same numbers dispatch() just
     * used. Every online phone is listed, with its estimated finish or the reason it couldn't take the task.
     */
    private fun explain(j: RunningJob, t: Int, chosen: WorkerState, allowed: List<WorkerState>): Why {
        val st = j.stage(t)
        val est = (chosen.inFlight.size + 1) * estimateMs(chosen, st.kind)
        val failed = failedOn[t].orEmpty().map { nameOf(it) }
        val reason = when {
            j.itemOf(t) in j.itemPins -> "Survey: each phone answers for itself (its own sensors or camera)"
            st.pinTo != null && (chosen.name == st.pinTo || chosen.id.v == st.pinTo) -> "This stage is pinned to ${chosen.name}"
            allowed.size == 1 -> "The only phone that can run it right now"
            else -> "Earliest estimated finish: ${Why.ms(est)}"
        }
        val retry = if (failed.isEmpty()) "" else "Retry after it failed on ${failed.joinToString()}. "
        return Why(retry + reason, options(j, t, chosen, allowed))
    }

    private fun options(j: RunningJob, t: Int, chosen: WorkerState, allowed: List<WorkerState>): List<Why.Option> {
        val kind = j.kindOf(t)
        return workers.values.filter { it.status != NodeStatus.DEAD }.map { w ->
            val blocked = when {
                w.caps.paused != null -> "paused: ${w.caps.paused}"
                kind !in w.caps.kinds -> "can't run $kind"
                w.status == NodeStatus.SUSPECT -> "not responding"
                failedOn[t]?.contains(w.id) == true -> "this task failed there"
                w !in allowed -> if (j.itemOf(t) in j.itemPins) "answers its own part of the survey" else "the stage is pinned to another phone"
                else -> null
            }
            if (blocked != null) return@map Why.Option(w.name, null, blocked, w === chosen)
            val queued = w.inFlight.size
            val avg = w.avgMs[kind]
            val speed = if (avg != null) "${Why.ms(avg)} per task" else "speed not measured yet, guessed ${Why.ms(estimateMs(w, kind))}"
            val note = when {
                queued >= config.maxInFlightPerWorker && w !== chosen -> "busy: $queued tasks queued ($speed)"
                queued == 0 -> "idle, $speed"
                else -> "$queued queued, $speed"
            }
            Why.Option(w.name, ((queued + 1) * estimateMs(w, kind)).toLong(), note, w === chosen)
        }.sortedWith(compareBy({ !it.chosen }, { it.estMs ?: Long.MAX_VALUE }))
    }

    private suspend fun assign(w: WorkerState, j: RunningJob, taskId: Int, speculative: Boolean, why: Why) {
        assignments.getOrPut(taskId) { mutableListOf() } += Assignment(w.id, clock(), 1, speculative, why)
        w.inFlight += taskId
        if (w.isLocal) runLocally(j, taskId) else sendAssign(w.id, j, taskId, 1)
    }

    /** The coordinator's own compute slot: same rules as a worker (one task at a time, skip if already done). */
    private fun runLocally(j: RunningJob, taskId: Int) {
        val compute = local ?: return
        val executor = compute.executors[j.kindOf(taskId)] ?: return
        scope.launch {
            var failure: String? = null
            val out = localSlot.withLock {
                val input = j.inputs[taskId]
                if (job !== j || taskId in j.done || input == null) return@withLock null
                val t0 = clock()
                try {
                    executor.execute(input) to (clock() - t0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e.message ?: e.javaClass.simpleName
                    null
                }
            }
            failure?.let { error ->
                if (job === j) onFailed(transport.localId, taskId, error)
                return@launch
            }
            if (out == null) {
                workers[transport.localId]?.inFlight?.remove(taskId)
                assignments[taskId]?.removeAll { it.node == transport.localId }
                return@launch
            }
            onResult(transport.localId, TaskResult(j.id, taskId, out.second), out.first)
        }
    }

    /** A task threw on [from]. Retried on another phone, unless it already failed on [MeshConfig.maxTaskFailures] phones. */
    private suspend fun onFailed(from: NodeId, taskId: Int, error: String) {
        val j = job ?: return
        if (taskId in j.done || j.itemOf(taskId) !in 0 until j.items) return
        workers[from]?.inFlight?.remove(taskId)
        assignments[taskId]?.removeAll { it.node == from }
        val phones = failedOn.getOrPut(taskId) { mutableSetOf() }.apply { add(from) }
        record(CoordinatorEvent.TaskFailed(taskId, j.kindOf(taskId), from, error, clock()))
        log("MESH task_failed job=${j.id} task=$taskId node=$from failures=${phones.size} error=${error.replace(' ', '_')}")
        if (phones.size >= config.maxTaskFailures) return fail(j, "task $taskId failed on ${phones.size} phones: $error")
        if (assignments[taskId].isNullOrEmpty()) {
            assignments.remove(taskId)
            if (taskId !in pending) pending.addFirst(taskId)
        }
        dispatch()
    }

    /** Stops [j] with an error: copies in flight are cancelled, workers drop its data, the caller gets [JobFailedException]. */
    private suspend fun fail(j: RunningJob, reason: String) {
        for ((t, copies) in assignments) copies.forEach { a ->
            if (workers[a.node]?.isLocal == false) send(a.node, Frame(TaskCancel(j.id, t)))
        }
        assignments.clear()
        pending.clear()
        workers.values.forEach { it.inFlight.clear() }
        record(CoordinatorEvent.JobFailed(j.id, reason, clock()))
        log("MESH job_failed job=${j.id} reason=${reason.replace(' ', '_')}")
        workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD }.forEach { send(it.id, Frame(JobDone(j.id))) }
        job = null
        j.finished.completeExceptionally(JobFailedException(reason))
        jobSlot.unlock()
    }

    private suspend fun tick() {
        val now = clock()
        sendRoster(now)
        // The coordinator's own phone has no heartbeat, so re-read its capabilities here (e.g. it just got internet).
        if (local != null) workers[transport.localId]?.let { me ->
            val caps = local.caps()
            val changed = caps.kinds.toSet() != me.caps.kinds.toSet() || caps.paused != me.caps.paused
            if (caps.paused != me.caps.paused) record(CoordinatorEvent.Paused(me.name, caps.paused, now))
            me.caps = caps
            if (changed) {
                log("MESH capabilities_changed node=${me.id} kinds=${caps.kinds.joinToString(",")}")
                dispatch()
            }
        }
        // Handshakes: re-send an OFFER that got no JOIN (it or the JOIN may have been dropped); give up after 10 s.
        for ((peer, pl) in links.entries.toList()) {
            if (pl.link != null || pl.closing) continue
            if (now - pl.since > 10 * config.heartbeatIntervalMs) {
                log("MESH handshake_timeout peer=$peer")
                links.remove(peer)
                transport.disconnect(peer)
            } else if (now - pl.offeredAt >= config.heartbeatIntervalMs) {
                pl.offeredAt = now
                transport.send(peer, Wire.offer(sessionSalt, pl.nonce))
            }
        }
        for (w in workers.values.toList()) {
            if (w.status == NodeStatus.DEAD || w.isLocal) continue
            val silentMs = now - w.lastSeen
            if (silentMs >= deadAfterMs(w)) {
                markDead(w.id, "missed_heartbeats=${silentMs / config.heartbeatIntervalMs}")
            } else if (silentMs >= suspectAfterMs(w) && w.status == NodeStatus.ALIVE) {
                w.status = NodeStatus.SUSPECT
                record(CoordinatorEvent.NodeSuspect(w.id, now))
                log("MESH node_suspect node=${w.id} silent_ms=$silentMs threshold_ms=${suspectAfterMs(w)}")
                // Probe before giving up: if only heartbeats were lost, the Pong revives it (see seen()).
                send(w.id, Frame(Ping(pingSeq++)))
            }
        }
        relayTick(now)
        val j = job ?: return
        for ((taskId, copies) in assignments.entries.toList()) {
            for (a in copies.toList()) {
                val holder = workers[a.node] ?: continue
                if (holder.isLocal || holder.status != NodeStatus.ALIVE) continue
                // Adaptive timeout: a slow phone legitimately takes longer, a fast one shouldn't wait 5 s for a lost message.
                val est = estimateMs(holder, j.kindOf(taskId))
                val timeout = maxOf(config.minTaskTimeoutMs.toDouble(), config.timeoutFactor * est * maxOf(1, holder.inFlight.size))
                if (now - a.sentAt >= timeout) {
                    a.attempt++
                    a.sentAt = now
                    record(CoordinatorEvent.TaskRetried(taskId, a.node, a.attempt, now))
                    sendAssign(a.node, j, taskId, a.attempt)
                }
            }
        }
        if (config.speculation) speculate(j) // a phone may just have become SUSPECT
    }

    /** Migration: a dead node's unfinished tasks go back to the FRONT of the queue, unless another copy is still running. */
    private suspend fun markDead(id: NodeId, reason: String) {
        val w = workers[id] ?: return
        if (w.status == NodeStatus.DEAD || w.isLocal) return
        val now = clock()
        w.status = NodeStatus.DEAD
        deadAt[id] = now
        val j = job
        val orphaned = w.inFlight.toList()
        w.inFlight.clear()
        val requeue = orphaned.filter { taskId ->
            val copies = assignments[taskId]
            copies?.removeAll { it.node == id }
            copies.isNullOrEmpty() && j != null && taskId !in j.done
        }
        requeue.forEach { assignments.remove(it) }
        requeue.asReversed().forEach { pending.addFirst(it) }
        val unfinished = orphaned.filter { j != null && it !in j.done }
        if (unfinished.isNotEmpty() && j != null) recovering[id] = unfinished.toMutableSet()
        record(CoordinatorEvent.NodeDead(id, now, orphaned.size, reason))
        log("MESH node_dead node=$id reason=$reason reassigned=${orphaned.size}")
        bench("detect_since_last_seen_ms", now - w.lastSeen, "node=$id")
        dispatch()
    }

    // ---------------- Feature #10: Relay outbox ----------------

    private val outbox = Outbox()
    /** Each phone's last shared position (from its check-ins). In memory only: gone when the session ends. */
    private val positions = linkedMapOf<String, RelayPosition>()
    private var relayDirty = false
    private var lastBoardAt = -1L
    private var lastSenders = emptyList<String>()

    /** The coordinator phone's own view of the outbox; called on the mesh thread whenever it changes. */
    var onRelayBoard: (RelayBoard) -> Unit = {}

    fun relayBoard() = RelayBoard(outbox.statuses(), positions.values.toList(), relaySenders().map { it.name })

    private fun relaySenders() = workers.values
        .filter { it.status == NodeStatus.ALIVE && TaskKinds.SMS in it.caps.kinds && it.caps.paused == null }

    /** A check-in / SOS posted on this (coordinator) phone. */
    suspend fun relayPost(m: RelayMessage) = postRelay(m.copy(from = localName))

    /**
     * Multi-hop: a check-in / SOS that hopped here from [origin], possibly a phone out of this coordinator's range. Posted
     * under the name it was written with (the hop links it came over are all authenticated with the pairing code).
     */
    suspend fun relayPostHopped(m: RelayMessage, origin: String) = postRelay(m.copy(from = origin))

    // ---------------- Multi-hop ----------------

    /** A hop packet from admitted phone [node] (named [name]). Set by MeshNode. */
    var onHop: suspend (node: NodeId, name: String, packet: ByteArray) -> Unit = { _, _, _ -> }

    /** Admitted phones that are alive: the coordinator links hop packets can go out on. */
    fun hopPeers(): List<Pair<NodeId, String>> =
        workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD }.map { it.id to it.name }

    suspend fun sendHop(node: NodeId, packet: ByteArray) {
        if (workers[node]?.takeIf { !it.isLocal && it.status != NodeStatus.DEAD } == null) return
        send(node, Frame(HopCarry, packet))
    }

    private suspend fun postRelay(m: RelayMessage) {
        if (m.lat != null && m.lon != null) positions[m.from] = RelayPosition(m.from, m.lat, m.lon, m.accuracyM, m.at)
        relayDirty = true
        // The same id again = a repost after a reconnect or a failover: already queued (or sent).
        if (outbox.post(m, clock())) log("MESH relay_posted id=${m.id} from=${m.from} kind=${m.kind} located=${m.lat != null}")
        relayTick(clock())
    }

    private suspend fun relayResult(id: String, phone: String, error: String?) {
        val now = clock()
        val ms = outbox.done(id, phone, error, now)
        if (error != null) log("MESH relay_failed id=$id via=$phone error=${error.replace(' ', '_')}")
        if (ms != null) bench("relay_delivery_ms", ms, "id=$id via=$phone")
        relayDirty = true
        relayTick(now)
    }

    /**
     * Every tick (and on every change): give waiting messages to phones that can send texts right now, put back what a
     * departed or silent sender held, and keep every phone's copy of the board fresh.
     */
    private suspend fun relayTick(now: Long) {
        val present = workers.values.filter { it.status != NodeStatus.DEAD }.map { it.name }.toSet()
        outbox.retain(present)
        outbox.expire(now)
        val senders = relaySenders()
        for ((m, phone) in outbox.plan(now, senders.map { it.name })) {
            relayDirty = true
            val w = senders.first { it.name == phone }
            log("MESH relay_send id=${m.id} via=$phone")
            if (w.isLocal) {
                scope.launch {
                    val error = try {
                        localSms?.invoke(m) ?: "this phone can't send texts"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e.message ?: e.javaClass.simpleName
                    }
                    relayResult(m.id, phone, error)
                }
            } else {
                send(w.id, Frame(RelaySend(m)))
            }
        }
        val names = senders.map { it.name }
        if (names != lastSenders) relayDirty = true // e.g. a phone just got signal: every screen should say so
        lastSenders = names
        if (!relayDirty && lastBoardAt >= 0 && now - lastBoardAt < BOARD_EVERY_MS) return
        relayDirty = false
        lastBoardAt = now
        val board = relayBoard()
        onRelayBoard(board)
        workers.values.filter { !it.isLocal && it.status != NodeStatus.DEAD }.forEach { send(it.id, Frame(board)) }
    }

    private suspend fun sendAssign(node: NodeId, j: RunningJob, taskId: Int, attempt: Int) {
        val input = j.inputs[taskId] ?: return
        send(node, Frame(TaskAssign(j.id, taskId, attempt, j.kindOf(taskId)), input))
    }

    private suspend fun send(node: NodeId, frame: Frame) {
        val l = links[node]?.link ?: return // never send anything unencrypted after the handshake
        transport.send(node, Wire.data(l.seal(FrameCodec.encode(frame))))
    }

    private fun record(e: CoordinatorEvent) {
        _events += e
    }

    private fun bench(metric: String, value: Long, extra: String) =
        log("BENCH spike=mesh env=$env metric=$metric value=$value $extra")

    private companion object {
        /** The board is re-sent this often even without changes, so a phone that just joined catches up. */
        const val BOARD_EVERY_MS = 3_000L
    }
}
