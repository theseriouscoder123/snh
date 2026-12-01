package dev.snh26.mesh

import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.Heartbeat
import dev.snh26.mesh.protocol.Hello
import dev.snh26.mesh.protocol.MeshMessage
import dev.snh26.mesh.protocol.Ping
import dev.snh26.mesh.protocol.Pong
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.protocol.TaskCancel
import dev.snh26.mesh.protocol.TaskResult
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
 * Worker: finds the coordinator, says Hello, heartbeats, and executes tasks one at a time.
 * Same threading rule as [Coordinator]: [scope] must be single-threaded (execution itself may switch dispatchers).
 */
class Worker(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val codec: FrameCodec,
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
        codec: FrameCodec,
        caps: () -> Capabilities,
        executor: TaskExecutor,
        config: MeshConfig = MeshConfig(),
        log: (String) -> Unit = {},
        clock: () -> Long = { System.nanoTime() / 1_000_000 },
    ) : this(transport, scope, codec, caps, mapOf(TaskKinds.HASH to executor), config, log, clock)

    private var coordinator: NodeId? = null
    private var connecting = false
    private var heartbeats: Job? = null
    private val results = mutableMapOf<Pair<String, Int>, ByteArray>()
    private val running = mutableSetOf<Pair<String, Int>>()
    private val slot = Mutex() // one compute slot per phone: an honest baseline for speed-up numbers

    private val cancelled = mutableSetOf<Pair<String, Int>>()

    var tasksExecuted = 0
        private set

    /** Tasks cancelled before they started (a copy finished first on another phone). */
    var tasksSkipped = 0
        private set

    fun start() {
        scope.launch {
            transport.startDiscovery()
            transport.events.collect { onEvent(it) }
        }
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            is TransportEvent.PeerFound -> if (coordinator == null && !connecting) {
                connecting = true
                transport.connect(e.peer)
            }
            is TransportEvent.Connected -> if (coordinator == null) {
                coordinator = e.peer
                connecting = false
                send(e.peer, Hello(transport.localId.v, caps()))
                heartbeats = scope.launch {
                    var seq = 0L
                    while (isActive) {
                        send(e.peer, Heartbeat(seq++, caps()))
                        delay(config.heartbeatIntervalMs)
                    }
                }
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
            is TransportEvent.Message -> onMessage(e.from, e.bytes)
        }
    }

    private fun lostCoordinator() {
        log("MESH coordinator_lost node=$coordinator")
        heartbeats?.cancel()
        coordinator = null
        connecting = false
        rediscover()
    }

    /** Rejoin: restart discovery so the coordinator is reported again as PeerFound (Nearby won't re-report on its own). */
    private fun rediscover() {
        scope.launch {
            delay(config.heartbeatIntervalMs) // brief back-off so a flapping radio doesn't spin
            if (coordinator == null && !connecting) {
                log("MESH rediscover")
                transport.startDiscovery()
            }
        }
    }

    val connectedTo: NodeId? get() = coordinator

    private suspend fun onMessage(from: NodeId, bytes: ByteArray) {
        val frame = try {
            codec.decode(bytes)
        } catch (ex: Exception) {
            log("MESH reject peer=$from reason=${ex.message}")
            return
        }
        val m = when (val msg = frame.message) {
            is Ping -> return send(from, Pong(msg.seq))
            is TaskCancel -> {
                cancelled += msg.jobId to msg.taskId
                return
            }
            is TaskAssign -> msg
            else -> return
        }
        val key = m.jobId to m.taskId
        results[key]?.let { // already done: the coordinator probably lost our result, so just resend it
            send(from, TaskResult(m.jobId, m.taskId), it)
            return
        }
        val executor = executors[m.kind] ?: run {
            log("MESH no_executor kind=${m.kind}") // shouldn't happen: the coordinator only sends kinds we advertise
            return
        }
        if (!running.add(key)) return // a retry arrived while we're still computing it
        scope.launch {
            val out = slot.withLock {
                // Queued behind another task, and meanwhile a copy finished elsewhere: don't waste the CPU.
                if (key in cancelled) return@withLock null
                val t0 = clock()
                executor.execute(frame.payload) to (clock() - t0)
            }
            running -= key
            if (out == null) {
                tasksSkipped++
                return@launch
            }
            results[key] = out.first
            tasksExecuted++
            send(from, TaskResult(m.jobId, m.taskId, computeMs = out.second), out.first)
        }
    }

    private suspend fun send(to: NodeId, msg: MeshMessage, payload: ByteArray = ByteArray(0)) =
        transport.send(to, codec.encode(Frame(msg, payload)))
}
