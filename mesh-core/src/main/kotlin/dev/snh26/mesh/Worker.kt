package dev.snh26.mesh

import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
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
import dev.snh26.mesh.protocol.MeshMessage
import dev.snh26.mesh.protocol.Ping
import dev.snh26.mesh.protocol.Pong
import dev.snh26.mesh.protocol.Roster
import dev.snh26.mesh.protocol.SubmitJob
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.protocol.PluginOffer
import dev.snh26.mesh.protocol.RelayBoard
import dev.snh26.mesh.protocol.RelayDone
import dev.snh26.mesh.protocol.RelayPost
import dev.snh26.mesh.protocol.RelaySend
import dev.snh26.mesh.relay.RelayMessage
import dev.snh26.mesh.protocol.TaskCancel
import dev.snh26.mesh.protocol.TaskFailed
import dev.snh26.mesh.protocol.TaskResult
import dev.snh26.mesh.protocol.Welcome
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.security.Role
import dev.snh26.mesh.security.SecureLink
import dev.snh26.mesh.security.Wire
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Worker: finds the coordinator, completes the secure handshake, heartbeats, and executes tasks one at a time.
 * Same threading rule as [Coordinator]: [scope] must be single-threaded (execution itself may switch dispatchers).
 *
 * Join sequence: Connected -> coordinator sends OFFER (salt + nonce) -> we derive the link key and send JOIN
 * (our nonce + encrypted Hello) -> coordinator approves -> Welcome. Only then do tasks arrive.
 */
class Worker(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val secret: MeshSecret,
    private val caps: () -> Capabilities,
    private val executors: Map<String, TaskExecutor>,
    private val config: MeshConfig = MeshConfig(),
    private val log: (String) -> Unit = {},
    /** Milliseconds; tests pass the virtual-time clock so measured compute times are meaningful. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    // ---- Feature #3: failover hooks (set by MeshNode) ----
    /** It's this phone's turn to become the coordinator (the old one is gone). Gets the last roster. */
    var onTakeOver: (Roster) -> Unit = {}
    /** Admitted by a coordinator (first time, or a new one after a failover). */
    var onActive: () -> Unit = {}
    /** A job this phone submitted: an item finished / the job finished. */
    var onItemResult: (result: ItemResult, output: ByteArray) -> Unit = { _, _ -> }
    var onJobFinished: (jobId: String, error: String?) -> Unit = { _, _ -> }
    /** Feature #5: another phone shared a plugin package. Not checked yet: the host checks it and asks its user. */
    var onPluginOffer: (pkg: ByteArray, sharedBy: String) -> Unit = { _, _ -> }
    /** Feature #10: send this Relay message as an SMS from this phone; null = sent, else why not. */
    var onRelaySend: suspend (RelayMessage) -> String? = { "this phone can't send texts" }
    /** Feature #10: the group's outbox and positions, as the coordinator last sent them. */
    var onRelayBoard: (RelayBoard) -> Unit = {}

    /** Multi-hop: a hop packet from the coordinator link (see dev.snh26.mesh.hop.HopRouter). */
    var onHop: suspend (packet: ByteArray) -> Unit = {}

    /** The coordinator's last roster: who is in the mesh and, in order, who takes over. */
    var roster: Roster? = null
        private set
    private var lastHeardFromCoordinator = 0L
    /** When the coordinator was lost (-1 = connected). Admitted again -> [lastOutageMs]. */
    private var lostAt = -1L
    /** How long the last outage lasted, from losing the coordinator to being admitted by the next one (feature #3). */
    var lastOutageMs: Long? = null
        private set
    private var collector: Job? = null
    private var stopped = false

    /** Convenience for the hash benchmark (tests, diagnostics): one executor for TaskKinds.HASH. */
    constructor(
        transport: Transport,
        scope: CoroutineScope,
        secret: MeshSecret,
        caps: () -> Capabilities,
        executor: TaskExecutor,
        config: MeshConfig = MeshConfig(),
        log: (String) -> Unit = {},
        clock: () -> Long = { System.nanoTime() / 1_000_000 },
    ) : this(transport, scope, secret, caps, mapOf(TaskKinds.HASH to executor), config, log, clock)

    /** DENIED: declined or wrong code. CLOSED: the coordinator closed the mesh. Both are final for this session. */
    enum class State { SEARCHING, CONNECTING, HANDSHAKE, AWAITING_APPROVAL, ACTIVE, DENIED, CLOSED }

    private val gaveUp get() = state == State.DENIED || state == State.CLOSED

    /** The coordinator closed the mesh for everyone (this phone has already stopped and deleted what it held). */
    var onClosed: () -> Unit = {}

    private var coordinator: NodeId? = null
    private var connecting = false
    private var link: SecureLink? = null
    private var heartbeats: Job? = null
    /** Bumped whenever the session with the coordinator ends: a task finishing later must not touch the new session. */
    private var session = 0
    /**
     * Results kept so a lost one can be resent without recomputing. Cleared on JobDone; also capped, because a
     * long-running pipeline stream (e.g. the live interpreter) never sends JobDone until it is closed.
     */
    private val results = object : LinkedHashMap<Pair<String, Int>, ByteArray>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int>, ByteArray>?) = size > MAX_CACHED_RESULTS
    }
    private val running = mutableMapOf<Pair<String, Int>, Job>()
    private val cancelled = mutableSetOf<Pair<String, Int>>()
    /** Tasks that failed here. A late resend of one (attempt > 1) is ignored: it would only fail again. */
    private val failedHere = mutableSetOf<Pair<String, Int>>()
    /** (session, job) pairs whose held results were already handed to that session's coordinator. */
    private val flushed = mutableSetOf<Pair<Int, String>>()
    private val slot = Mutex() // one compute slot per phone: an honest baseline for speed-up numbers

    var state = State.SEARCHING
        private set

    /** Why joining failed, for the UI (e.g. "wrong pairing code"). */
    var lastError: String? = null
        private set

    /** The 4-digit code to compare with the coordinator's screen while it approves us. */
    val verifyCode: String? get() = link?.verifyCode

    var tasksExecuted = 0
        private set

    /** Tasks cancelled before they started (a copy finished first on another phone). */
    var tasksSkipped = 0
        private set

    /** Data minimisation, made visible: what this phone currently holds on behalf of the mesh. */
    data class HeldData(val cachedResults: Int, val cachedBytes: Long, val running: Int)

    fun heldData() = HeldData(results.size, results.values.sumOf { it.size.toLong() }, running.size)

    val connectedTo: NodeId? get() = coordinator

    fun start() {
        collector = scope.launch {
            transport.startDiscovery()
            transport.events.collect { onEvent(it) }
        }
    }

    /** Stops being a worker (this phone is becoming the coordinator). Hands the transport over to it. */
    fun stop() {
        stopped = true
        collector?.cancel()
        heartbeats?.cancel()
        running.values.forEach { it.cancel() }
        running.clear()
        results.clear()
    }

    /**
     * Feature #3: submit a job from this phone. Each finished item comes back via [onItemResult]. [items] = the job's own
     * numbers for [inputs] (after a failover only the missing ones are resent). False if not connected right now.
     */
    /** Feature #5: shares a plugin package with the mesh (the coordinator passes it on). False if not connected. */
    suspend fun sharePlugin(pkg: ByteArray): Boolean {
        val c = coordinator ?: return false
        if (state != State.ACTIVE) return false
        send(c, PluginOffer(transport.localId.v), pkg)
        return true
    }

    /** Feature #10: posts a check-in / SOS to the group's outbox. False if not connected right now. */
    suspend fun relayPost(m: RelayMessage): Boolean {
        val c = coordinator ?: return false
        if (state != State.ACTIVE) return false
        send(c, RelayPost(m))
        return true
    }

    /** Multi-hop: sends a hop packet to the coordinator. False if not admitted right now. */
    suspend fun sendHop(packet: ByteArray): Boolean {
        val c = coordinator ?: return false
        if (state != State.ACTIVE) return false
        send(c, HopCarry, packet)
        return true
    }

    suspend fun submit(jobId: String, stages: List<Stage>, items: List<Int>, inputs: List<ByteArray>): Boolean {
        val c = coordinator ?: return false
        if (state != State.ACTIVE) return false
        send(c, SubmitJob(jobId, stages, items), Blobs.encode(inputs))
        return true
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            is TransportEvent.PeerFound -> if (coordinator == null && !connecting && !gaveUp) {
                connecting = true
                state = State.CONNECTING
                transport.connect(e.peer)
            }
            is TransportEvent.Connected -> if (coordinator == null) {
                coordinator = e.peer
                connecting = false
                state = State.HANDSHAKE // wait for the coordinator's OFFER
                // Measured on phones: scanning while connected competes for the radio and stalls the link.
                // rediscover() starts scanning again if the coordinator is lost.
                transport.stopDiscovery()
            }
            is TransportEvent.Disconnected -> when {
                e.peer == coordinator -> lostCoordinator()
                coordinator == null -> { // a failed connection attempt: look again
                    connecting = false
                    rediscover()
                }
            }
            // PeerLost only means the advertisement vanished; an established connection can outlive it.
            // So it never ends a live session (Disconnected and heartbeats do that).
            is TransportEvent.PeerLost -> Unit
            is TransportEvent.Message -> if (e.from == coordinator) onBytes(e.from, e.bytes)
        }
    }

    /**
     * Data minimisation: without a coordinator nothing we hold is useful to anyone. Stop running tasks and delete
     * cached inputs/results, then look for the coordinator again (unless we were declined).
     */
    private fun lostCoordinator() {
        log("MESH coordinator_lost node=$coordinator")
        heartbeats?.cancel()
        // Feature #3: tasks already running may finish, and finished results are kept (not sent): if a new coordinator
        // takes over and asks for the same task, the answer is ready without recomputing. Data minimisation still
        // applies: if no coordinator comes back within HOLD_RESULTS_MS, everything held is deleted.
        cancelled.clear()
        session++
        if (lostAt < 0) lostAt = clock()
        val lost = roster?.coordinator
        coordinator = null
        link = null
        connecting = false
        if (gaveUp || stopped) return
        state = State.SEARCHING
        val mySession = session
        scope.launch {
            delay(HOLD_RESULTS_MS)
            if (session == mySession && coordinator == null) {
                log("MESH held_results_deleted count=${results.size}")
                running.values.forEach { it.cancel() }
                running.clear()
                results.clear()
            }
        }
        val r = roster
        // Wait a grace period first: a link can drop while the coordinator is fine (radio glitch); then we just rejoin it.
        val wait = if (r != null && lost != null) {
            Succession.takeoverDelayMs(r.successors, lost, transport.localId.v, config.takeoverStepMs)?.plus(config.takeoverGraceMs)
        } else null
        if (r != null && wait != null) {
            log("MESH takeover_turn lost=$lost wait_ms=$wait")
            scope.launch {
                delay(wait)
                // Still nobody to join (the phones before us in line didn't show up): our turn.
                if (session == mySession && coordinator == null && !connecting && !stopped) {
                    log("MESH taking_over lost=$lost term=${r.term + 1}")
                    onTakeOver(r)
                }
            }
        }
        rediscover() // look for the old coordinator (or a new one) meanwhile
    }

    /** Rejoin: restart discovery so the coordinator is reported again as PeerFound (Nearby won't re-report on its own). */
    private fun rediscover() {
        scope.launch {
            delay(config.heartbeatIntervalMs) // brief back-off so a flapping radio doesn't spin
            if (coordinator == null && !connecting && !gaveUp) {
                log("MESH rediscover")
                transport.startDiscovery()
            }
        }
    }

    private suspend fun onBytes(from: NodeId, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        try {
            when (bytes[0]) {
                Wire.OFFER -> onOffer(from, Wire.parseOffer(bytes))
                Wire.REJECT -> {
                    lastError = Wire.body(bytes).decodeToString()
                    log("MESH join_rejected reason=$lastError")
                    state = State.DENIED // don't hammer the coordinator with a code it already rejected
                    transport.disconnect(from)
                }
                Wire.DATA -> {
                    val l = link ?: throw SecurityException("data before handshake")
                    val frame = FrameCodec.decode(l.open(Wire.body(bytes)))
                    lastHeardFromCoordinator = clock()
                    onFrame(from, frame)
                }
                else -> throw SecurityException("unknown wire type ${bytes[0]}")
            }
        } catch (ex: SecurityException) {
            log("MESH reject peer=$from reason=${ex.message}")
        }
    }

    private suspend fun onOffer(from: NodeId, offer: Wire.Offer) {
        val current = link
        if (current == null || !current.coordinatorNonce.contentEquals(offer.nonce)) {
            // New session (or first contact): fresh nonce, fresh link key. PBKDF2 runs here once per session.
            val t0 = System.nanoTime()
            val key = secret.sessionKey(offer.salt)
            log("MESH key_derived ms=${(System.nanoTime() - t0) / 1_000_000} iterations=${MeshSecret.PBKDF2_ITERATIONS}")
            link = SecureLink(key, offer.nonce, MeshSecret.randomBytes(MeshSecret.NONCE_LEN), Role.WORKER)
            state = State.AWAITING_APPROVAL
            startHeartbeats(from)
        }
        // Also reached when the coordinator re-sends its OFFER because our JOIN was lost: just answer again.
        val l = link!!
        transport.send(from, Wire.join(l.workerNonce, l.seal(FrameCodec.encode(Frame(Hello(transport.localId.v, caps()))))))
    }

    private fun startHeartbeats(to: NodeId) {
        heartbeats?.cancel()
        heartbeats = scope.launch {
            var seq = 0L
            lastHeardFromCoordinator = clock()
            while (isActive) {
                send(to, Heartbeat(seq++, caps(), welcomed = state == State.ACTIVE))
                delay(config.heartbeatIntervalMs)
                // Feature #3: the coordinator sends a roster every second. Silence means it is gone, even if the radio
                // never reported a disconnect (a phone that dies or loses power doesn't say goodbye).
                if (roster != null && clock() - lastHeardFromCoordinator > config.deadAfterMissed * config.heartbeatIntervalMs) {
                    log("MESH coordinator_silent ms=${clock() - lastHeardFromCoordinator}")
                    transport.disconnect(to)
                    if (coordinator == to) lostCoordinator()
                    return@launch
                }
            }
        }
    }

    private suspend fun onFrame(from: NodeId, frame: Frame) {
        val m = when (val msg = frame.message) {
            is Welcome -> {
                if (state != State.ACTIVE) {
                    log("MESH welcomed verify=${link?.verifyCode}")
                    state = State.ACTIVE
                    noteRejoined()
                    onActive()
                }
                return
            }
            is Roster -> {
                roster = msg
                return
            }
            is ItemResult -> return onItemResult(msg, frame.payload)
            is JobFinished -> return onJobFinished(msg.jobId, msg.error)
            is PluginOffer -> return onPluginOffer(frame.payload, msg.sharedBy)
            is RelayBoard -> return onRelayBoard(msg)
            is HopCarry -> return if (state == State.ACTIVE) onHop(frame.payload) else Unit
            is RelaySend -> {
                // Sending can take seconds (the radio): don't hold up heartbeats. The answer goes to whichever
                // coordinator we have when it finishes (after a failover, the new one simply learns it was sent).
                scope.launch {
                    val error = onRelaySend(msg.msg)
                    coordinator?.let { send(it, RelayDone(msg.msg.id, error)) }
                }
                return
            }
            is MeshClosed -> {
                // Not a failure: nobody takes over. Stop work and delete everything this phone holds for the mesh.
                state = State.CLOSED
                lastError = "the coordinator closed the mesh"
                log("MESH mesh_closed_by_coordinator held_deleted=${results.size}")
                heartbeats?.cancel()
                running.values.forEach { it.cancel() }
                running.clear()
                results.clear()
                onClosed()
                return
            }
            is Denied -> {
                state = State.DENIED
                lastError = "declined by the coordinator"
                log("MESH join_denied")
                return
            }
            is JobDone -> {
                results.keys.removeAll { it.first == msg.jobId }
                cancelled.removeAll { it.first == msg.jobId }
                return
            }
            is Ping -> return send(from, Pong(msg.seq))
            is TaskCancel -> {
                cancelled += msg.jobId to msg.taskId
                if (cancelled.size > 4 * MAX_CACHED_RESULTS) cancelled.remove(cancelled.first())
                return
            }
            is TaskAssign -> msg
            else -> return
        }
        if (state != State.ACTIVE) {
            state = State.ACTIVE // a task means we were admitted, even if the Welcome itself was lost
            noteRejoined()
            onActive()
        }
        val key = m.jobId to m.taskId
        // Feature #3: the first task of a job from this coordinator. If we hold other results of the same job (computed
        // while the old coordinator was gone), hand them all over now, so nobody recomputes them.
        if (flushed.add(session to m.jobId)) {
            results.filterKeys { it.first == m.jobId && it != key }.forEach { (k, out) ->
                log("MESH result_handed_over job=${k.first} task=${k.second}")
                send(from, TaskResult(k.first, k.second), out)
            }
        }
        results[key]?.let { // already done: the coordinator probably lost our result, so just resend it
            log("MESH result_from_cache job=${m.jobId} task=${m.taskId}")
            send(from, TaskResult(m.jobId, m.taskId), it)
            return
        }
        val executor = executors[m.kind] ?: run {
            log("MESH no_executor kind=${m.kind}") // shouldn't happen: the coordinator only sends kinds we advertise
            return
        }
        if (key in running) return // a retry arrived while we're still computing it
        if (m.attempt > 1 && key in failedHere) return // a resend of a task that already failed here
        val mySession = session
        running[key] = scope.launch {
            var failure: String? = null
            val out = slot.withLock {
                // Queued behind another task, and meanwhile a copy finished elsewhere: don't waste the CPU.
                if (key in cancelled || mySession != session) return@withLock null
                val t0 = clock()
                try {
                    executor.execute(frame.payload) to (clock() - t0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // E.g. a plugin that crashed or ran too long. Only this task fails; the coordinator decides what next.
                    failure = e.message ?: e.javaClass.simpleName
                    null
                }
            }
            running -= key
            failure?.let { error ->
                failedHere += key
                if (failedHere.size > MAX_CACHED_RESULTS) failedHere.remove(failedHere.first())
                log("MESH task_failed job=${m.jobId} task=${m.taskId} kind=${m.kind} error=${error.replace(' ', '_')}")
                if (mySession == session) send(from, TaskFailed(m.jobId, m.taskId, error.take(200)))
                return@launch
            }
            if (out == null) {
                tasksSkipped++
                return@launch
            }
            // Kept until JobDone, so a lost result can be resent without recomputing; and if the coordinator went away
            // meanwhile, a new coordinator asking for the same task gets it from here (feature #3).
            results[key] = out.first
            tasksExecuted++
            if (mySession != session) return@launch // not connected to the coordinator that asked: just keep it
            send(from, TaskResult(m.jobId, m.taskId, computeMs = out.second), out.first)
        }
    }

    private fun noteRejoined() {
        if (lostAt < 0) return
        lastOutageMs = clock() - lostAt
        lostAt = -1
        log("MESH rejoined outage_ms=$lastOutageMs")
    }

    private companion object {
        const val MAX_CACHED_RESULTS = 64
        /** Without a coordinator, held results are deleted after this long (data minimisation). */
        const val HOLD_RESULTS_MS = 60_000L
    }

    private suspend fun send(to: NodeId, msg: MeshMessage, payload: ByteArray = ByteArray(0)) {
        val l = link ?: return
        transport.send(to, Wire.data(l.seal(FrameCodec.encode(Frame(msg, payload)))))
    }
}
