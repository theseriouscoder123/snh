package dev.snh26.mesh

import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.ItemResult
import dev.snh26.mesh.protocol.RelayBoard
import dev.snh26.mesh.relay.RelayMessage
import dev.snh26.mesh.relay.RelayState
import dev.snh26.mesh.hop.HopHeader
import dev.snh26.mesh.hop.HopKinds
import dev.snh26.mesh.hop.HopLinks
import dev.snh26.mesh.hop.HopRouter
import dev.snh26.mesh.sync.SpeakerClock
import dev.snh26.mesh.sync.SpeakerKinds
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.LinkMux
import dev.snh26.mesh.transport.Transport
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * One phone in the mesh, whatever its role. Feature #3: it starts as coordinator or worker, and a worker turns itself
 * into the coordinator when the old one disappears and it is its turn (see Succession). It also runs the jobs this
 * phone submitted, so any phone can start a job and see it finish even if the coordinator is lost on the way.
 *
 * Same threading rule as Coordinator/Worker: [scope] must be single-threaded.
 */
class MeshNode(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val secret: MeshSecret,
    private val caps: () -> Capabilities,
    private val executors: Map<String, TaskExecutor>,
    private val config: MeshConfig = MeshConfig(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val env: String = "fake",
    private val log: (String) -> Unit = {},
    private val onTaskDone: (StageDone) -> Unit = {},
    /** This phone just became the coordinator after a failover (term = the new term). */
    private val onTookOver: (term: Int, lost: String) -> Unit = { _, _ -> },
    /** Lets the host customise what its own coordinator computes (e.g. the simulator hides internet). */
    private val localCaps: () -> Capabilities = caps,
    /** This (worker) phone was admitted again after losing the coordinator, [outageMs] later. */
    private val onRejoined: (outageMs: Long) -> Unit = {},
    /** Feature #5: another phone shared a plugin package with the mesh (not checked yet: the host checks and asks). */
    private val onPluginOffer: (pkg: ByteArray, sharedBy: String) -> Unit = { _, _ -> },
    /** Feature #10: sends one Relay message as an SMS from this phone. Null = sent; otherwise the reason it wasn't. */
    private val smsSender: suspend (RelayMessage) -> String? = { "this phone can't send texts" },
    /** Feature #10: the group's outbox and positions changed (whatever this phone's role). */
    private val onRelayBoard: (RelayBoard) -> Unit = {},
    /** This (worker) phone was told the mesh is closed: the host ends the session. */
    private val onClosed: () -> Unit = {},
    /** Multi-hop: a group packet for this phone (chat, file...), with how many hops it made. */
    private val onHop: (header: HopHeader, payload: ByteArray, hops: Int) -> Unit = { _, _, _ -> },
    /** Wall clock for multi-hop packets (shown to people). */
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    /** Synced speakers: the steady clock playback is scheduled on (tests give each phone its own skew). */
    private val syncClock: () -> Long = clock,
) {
    val name: String get() = transport.localId.v

    // ---------------- Multi-hop (see dev.snh26.mesh.hop) ----------------

    /** Extended range: one radio split into coordinator links and hop links. Otherwise the transport as it is. */
    private val mux = if (config.extendedRange) LinkMux(transport, scope) else null
    private val starTransport: Transport = mux?.star ?: transport

    /** Group packets: over the coordinator links always, and over the hop links in an extended-range session. */
    val hop = HopRouter(name, clock, wallClock, log)
    private val hopLinks = mux?.let { HopLinks(transport, it.hop, scope, name, secret, hop, log) }
    private var beacons: Job? = null
    private var clockAsks: Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    init {
        hop.ports = { starPorts() + (hopLinks?.ports() ?: emptyList()) }
        hop.onDeliver = { h, payload, hops ->
            if (h.kind == SpeakerKinds.TIME_Q || h.kind == SpeakerKinds.TIME_A) {
                // Synced speakers: clock questions and answers are handled here, never shown.
                scope.launch { speakerClock.onPacket(h) }
            } else {
                // A check-in / SOS that hopped here: the coordinator puts it in the group's outbox.
                if (h.kind == HopKinds.RELAY) coordinator?.let { c ->
                    runCatching { json.decodeFromString(RelayMessage.serializer(), payload.decodeToString()) }.getOrNull()
                        ?.let { m -> scope.launch { c.relayPostHopped(m, h.origin) } }
                }
                onHop(h, payload, hops)
            }
        }
    }

    // ---------------- Synced speakers: one clock for the group (see dev.snh26.mesh.sync) ----------------

    val speakerClock = SpeakerClock(hop, syncClock, env, log)

    /** The coordinator's clock now (exact on the coordinator itself); null until this phone has synced. */
    fun coordinatorTime(): Long? = if (coordinator != null) syncClock() else speakerClock.sync.toCoordinator(syncClock())

    /** A moment on the coordinator's clock, on this phone's [syncClock]. */
    fun toLocalTime(coordinatorMs: Long): Long? = if (coordinator != null) coordinatorMs else speakerClock.sync.toLocal(coordinatorMs)

    fun localTime(): Long = syncClock()

    private fun coordinatorName(): String? =
        worker?.roster?.coordinator ?: hop.reachable().firstOrNull { it.role == "coordinator" }?.name

    /**
     * Every phone but the coordinator keeps asking the coordinator's time: five quick questions to get a good first
     * estimate, then one every few seconds so the estimate follows clock drift. A new coordinator (failover) starts over.
     */
    private fun startClockAsks() {
        if (clockAsks != null) return
        clockAsks = scope.launch {
            var asked: String? = null
            while (isActive) {
                val c = if (coordinator == null) coordinatorName() else null
                if (c != asked) speakerClock.sync.clear()
                asked = c
                if (c != null) speakerClock.ask(c)
                delay(if (speakerClock.sync.count < 5) 400 else 3_000)
            }
        }
    }

    /** Neighbour names over hop links (extended range only). */
    val hopNeighbours: List<String> get() = hopLinks?.neighbours ?: emptyList()

    /** Sends a group packet (to everyone, or to one phone by name). */
    suspend fun hopSend(kind: String, payload: ByteArray = ByteArray(0), to: String? = null, meta: Map<String, String> = emptyMap()) =
        hop.send(kind, payload, to, meta)

    private fun starPorts(): List<HopRouter.Port> {
        coordinator?.let { c ->
            return c.hopPeers().map { (id, peerName) -> port("star:${id.v}", peerName) { c.sendHop(id, it) } }
        }
        val w = worker ?: return emptyList()
        if (w.state != Worker.State.ACTIVE) return emptyList()
        return listOf(port("star:coordinator", w.roster?.coordinator ?: "coordinator") { w.sendHop(it) })
    }

    private fun port(key: String, peer: String, out: suspend (ByteArray) -> Unit) = object : HopRouter.Port {
        override val key = key
        override val peer = peer
        override suspend fun send(packet: ByteArray) = out(packet)
    }

    private fun hopRole() = when {
        coordinator != null -> "coordinator"
        worker?.state == Worker.State.ACTIVE -> "worker"
        else -> "relay" // out of the coordinator's range (or still joining): reachable through other phones only
    }

    /** Once per session: hop links (extended range) and the "here" beacon. */
    private fun startHop(asCoordinator: Boolean) {
        if (beacons != null) return
        // The coordinator opens no hop links: every phone in its range is already linked to it directly, and a hop
        // link to such a phone would take over that phone's coordinator link (two phones share one connection).
        if (!asCoordinator) hopLinks?.start(advertise = true)
        startClockAsks()
        beacons = scope.launch {
            while (isActive) {
                hop.beacon(hopRole())
                delay(HopRouter.BEACON_MS)
            }
        }
    }

    var coordinator: Coordinator? = null
        private set
    var worker: Worker? = null
        private set

    fun startCoordinator(
        term: Int = 1,
        preApproved: Set<String> = emptySet(),
        preBanned: Set<String> = emptySet(),
        requireApproval: Boolean = config.requireApproval,
    ): Coordinator =
        Coordinator(
            starTransport, scope, secret, config, clock, env, log,
            local = LocalCompute(localCaps, executors), localName = name, onTaskDone = onTaskDone,
            term = term, preApproved = preApproved, preBanned = preBanned,
            localSms = ::sendText, requireApproval = requireApproval,
        ).also {
            coordinator = it
            it.onPluginOffer = onPluginOffer
            it.onRelayBoard = ::boardArrived
            it.onHop = { node, _, packet -> hop.receive("star:${node.v}", packet) }
            it.start()
            startHop(asCoordinator = true)
        }

    fun startWorker(): Worker = Worker(starTransport, scope, secret, caps, executors, config, log, clock).also { w ->
        w.onHop = { packet -> hop.receive("star:coordinator", packet) }
        worker = w
        w.onTakeOver = { r -> scope.launch { takeOver(r.term, r.coordinator, r.successors.toSet(), r.banned.toSet(), r.requireApproval) } }
        w.onClosed = onClosed
        w.onActive = {
            w.lastOutageMs?.let { if (w.state == Worker.State.ACTIVE) onRejoined(it) }
            scope.launch {
                owned.values.toList().forEach { dispatch(it) } // (re)send jobs to the new coordinator
                myRelay.values.toList().forEach { w.relayPost(it) } // and messages not confirmed sent yet
            }
        }
        w.onRelaySend = ::sendText
        w.onRelayBoard = ::boardArrived
        w.onItemResult = { r, out -> owned[r.jobId]?.let { record(it, r.item, out, r) } }
        w.onPluginOffer = onPluginOffer
        w.onJobFinished = { id, error -> if (error != null) owned[id]?.done?.completeExceptionally(IllegalStateException(error)) }
        w.start()
        startHop(asCoordinator = false)
    }

    /** Feature #5: shares a plugin package with every other phone in the mesh. False if not connected. */
    suspend fun sharePlugin(pkg: ByteArray): Boolean {
        coordinator?.let { it.sharePlugin(pkg); return true }
        return worker?.sharePlugin(pkg) ?: false
    }

    /** Worker -> coordinator. The phones from the old roster are let in without approval: they were already approved. */
    private suspend fun takeOver(
        oldTerm: Int, lost: String, members: Set<String>, banned: Set<String> = emptySet(), requireApproval: Boolean = false,
    ) {
        val w = worker ?: return
        w.stop()
        worker = null
        startCoordinator(oldTerm + 1, members, banned, requireApproval)
        log("MESH took_over lost=$lost term=${oldTerm + 1} members=${members.size}")
        onTookOver(oldTerm + 1, lost)
        owned.values.toList().forEach { dispatch(it) } // this phone's own unfinished jobs now run here
        myRelay.values.toList().forEach { coordinator?.relayPost(it) } // and its messages not sent yet
    }

    // ---------------- Feature #10: Relay ----------------

    /**
     * Messages posted on this phone and not yet seen as SENT. Kept here, not only on the coordinator: if the coordinator
     * is lost, they are posted again to the next one (same id, so nothing is queued twice).
     */
    private val myRelay = linkedMapOf<String, RelayMessage>()

    /** Texts this phone sent (or is sending), by message id: a repeated request is answered without texting again. */
    private val texting = mutableMapOf<String, Deferred<String?>>()

    /** Posts a check-in / SOS to the group's outbox. It is kept on this phone until the board shows it sent. */
    suspend fun relayPost(m: RelayMessage) {
        myRelay[m.id] = m
        coordinator?.let { return it.relayPost(m) }
        val sent = worker?.relayPost(m) ?: false
        if (!sent) {
            log("MESH relay_held id=${m.id} reason=not_connected") // posted on the next (re)join
            // Multi-hop: not linked to the coordinator, but maybe to phones that are: let it hop there.
            if (hop.ports().isNotEmpty()) {
                hop.send(HopKinds.RELAY, json.encodeToString(RelayMessage.serializer(), m).encodeToByteArray())
                log("MESH relay_hopped id=${m.id}")
            }
        }
    }

    /** This phone's messages that haven't reached a coordinator's board yet (e.g. posted while disconnected). */
    fun unconfirmedRelay(): List<RelayMessage> = myRelay.values.toList()

    private fun boardArrived(b: RelayBoard) {
        b.messages.filter { it.state == RelayState.SENT }.forEach { myRelay.remove(it.id) }
        onRelayBoard(b)
    }

    private suspend fun sendText(m: RelayMessage): String? {
        val d = texting.getOrPut(m.id) {
            scope.async {
                try {
                    smsSender(m)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
            }
        }
        val error = d.await()
        if (error != null) texting.remove(m.id) // not sent: it may be tried here again later
        return error
    }

    // ---------------- Jobs submitted from this phone ----------------

    private class OwnedJob(
        val id: String,
        val stages: List<Stage>,
        val inputs: List<ByteArray>,
        val onItem: (item: Int, output: ByteArray, info: ItemResult) -> Unit,
    ) {
        val finals = mutableMapOf<Int, ByteArray>()
        val done = CompletableDeferred<List<ByteArray>>()
    }

    private val owned = mutableMapOf<String, OwnedJob>()

    /**
     * Runs a job from this phone, whatever its role, and returns the outputs in input order. On a worker the job goes to
     * the coordinator; if the coordinator is lost, the unfinished items are resent to the next one (finished items are
     * kept here, and workers answer tasks they already computed from their cache).
     */
    suspend fun submit(
        id: String,
        stages: List<Stage>,
        inputs: List<ByteArray>,
        /** Each finished item, with who computed it, its timing and why that phone got it (see ItemResult). */
        onItem: (item: Int, output: ByteArray, info: ItemResult) -> Unit = { _, _, _ -> },
    ): List<ByteArray> {
        val j = OwnedJob(id, stages, inputs, onItem)
        owned[id] = j
        try {
            dispatch(j)
            return j.done.await()
        } finally {
            owned.remove(id)
        }
    }

    /** Items of [j] not finished yet, as of now. */
    fun missingItems(id: String): List<Int>? = owned[id]?.let { j -> j.inputs.indices.filter { it !in j.finals } }

    private suspend fun dispatch(j: OwnedJob) {
        val items = j.inputs.indices.filter { it !in j.finals }
        if (items.isEmpty()) return complete(j)
        val c = coordinator
        if (c != null) {
            scope.launch {
                try {
                    c.runPipeline(j.id, j.stages, items.map { j.inputs[it] }, itemIds = items, onStage = { d ->
                        if (d.isFinal) record(j, items[d.item], d.output, d.toItemResult(j.id, items[d.item]))
                    })
                } catch (e: Exception) {
                    j.done.completeExceptionally(e)
                }
            }
        } else {
            // Not connected right now: onActive resends it as soon as a coordinator admits us.
            val sent = worker?.submit(j.id, j.stages, items, items.map { j.inputs[it] }) ?: false
            log("MESH job_sent job=${j.id} items=${items.size} sent=$sent")
        }
    }

    private fun record(j: OwnedJob, item: Int, out: ByteArray, info: ItemResult) {
        if (item !in j.inputs.indices || item in j.finals) return
        j.finals[item] = out
        j.onItem(item, out, info)
        if (j.finals.size == j.inputs.size) complete(j)
    }

    private fun complete(j: OwnedJob) {
        j.done.complete(j.inputs.indices.map { j.finals.getValue(it) })
    }
}
