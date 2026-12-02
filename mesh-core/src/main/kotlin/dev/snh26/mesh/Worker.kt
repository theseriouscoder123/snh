package dev.snh26.mesh

import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.Denied
import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.Heartbeat
import dev.snh26.mesh.protocol.Hello
import dev.snh26.mesh.protocol.JobDone
import dev.snh26.mesh.protocol.MeshMessage
import dev.snh26.mesh.protocol.Ping
import dev.snh26.mesh.protocol.Pong
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.protocol.TaskCancel
import dev.snh26.mesh.protocol.TaskResult
import dev.snh26.mesh.protocol.Welcome
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.security.Role
import dev.snh26.mesh.security.SecureLink
import dev.snh26.mesh.security.Wire
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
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

    enum class State { SEARCHING, CONNECTING, HANDSHAKE, AWAITING_APPROVAL, ACTIVE, DENIED }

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
        scope.launch {
            transport.startDiscovery()
            transport.events.collect { onEvent(it) }
        }
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            is TransportEvent.PeerFound -> if (coordinator == null && !connecting && state != State.DENIED) {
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
        running.values.forEach { it.cancel() }
        running.clear()
        results.clear()
        cancelled.clear()
        session++
        coordinator = null
        link = null
        connecting = false
        if (state != State.DENIED) {
            state = State.SEARCHING
            rediscover()
        }
    }

    /** Rejoin: restart discovery so the coordinator is reported again as PeerFound (Nearby won't re-report on its own). */
    private fun rediscover() {
        scope.launch {
            delay(config.heartbeatIntervalMs) // brief back-off so a flapping radio doesn't spin
            if (coordinator == null && !connecting && state != State.DENIED) {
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
                    onFrame(from, FrameCodec.decode(l.open(Wire.body(bytes))))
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
            while (isActive) {
                send(to, Heartbeat(seq++, caps(), welcomed = state == State.ACTIVE))
                delay(config.heartbeatIntervalMs)
            }
        }
    }

    private suspend fun onFrame(from: NodeId, frame: Frame) {
        val m = when (val msg = frame.message) {
            is Welcome -> {
                if (state != State.ACTIVE) log("MESH welcomed verify=${link?.verifyCode}")
                state = State.ACTIVE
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
        state = State.ACTIVE // a task means we were admitted, even if the Welcome itself was lost
        val key = m.jobId to m.taskId
        results[key]?.let { // already done: the coordinator probably lost our result, so just resend it
            send(from, TaskResult(m.jobId, m.taskId), it)
            return
        }
        val executor = executors[m.kind] ?: run {
            log("MESH no_executor kind=${m.kind}") // shouldn't happen: the coordinator only sends kinds we advertise
            return
        }
        if (key in running) return // a retry arrived while we're still computing it
        val mySession = session
        running[key] = scope.launch {
            val out = slot.withLock {
                // Queued behind another task, and meanwhile a copy finished elsewhere: don't waste the CPU.
                if (key in cancelled || mySession != session) return@withLock null
                val t0 = clock()
                executor.execute(frame.payload) to (clock() - t0)
            }
            if (mySession != session) return@launch // the coordinator went away meanwhile: drop it
            running -= key
            if (out == null) {
                tasksSkipped++
                return@launch
            }
            results[key] = out.first // kept only until JobDone, so a lost result can be resent without recomputing
            tasksExecuted++
            send(from, TaskResult(m.jobId, m.taskId, computeMs = out.second), out.first)
        }
    }

    private companion object {
        const val MAX_CACHED_RESULTS = 64
    }

    private suspend fun send(to: NodeId, msg: MeshMessage, payload: ByteArray = ByteArray(0)) {
        val l = link ?: return
        transport.send(to, Wire.data(l.seal(FrameCodec.encode(Frame(msg, payload)))))
    }
}
