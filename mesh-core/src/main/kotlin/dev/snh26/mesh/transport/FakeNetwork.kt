package dev.snh26.mesh.transport

import dev.snh26.mesh.transport.TransportEvent.Connected
import dev.snh26.mesh.transport.TransportEvent.Disconnected
import dev.snh26.mesh.transport.TransportEvent.Message
import dev.snh26.mesh.transport.TransportEvent.PeerFound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Deterministic in-memory network for tests. Run it on a kotlinx-coroutines-test scope so that latency and
 * timeouts use virtual time (a 10 s failover test finishes in milliseconds).
 *
 * Model (simple on purpose, and easy to explain):
 * - each node has ONE radio: its outgoing messages are serialised at [Config.bytesPerSecond];
 * - every message then takes latencyMean ± jitter to arrive;
 * - each message is independently dropped with [Config.dropProbability];
 * - [kill] silently removes a node (peers are NOT told, so heartbeats must detect it, like airplane mode).
 * Must be used from a single-threaded dispatcher (the test dispatcher is).
 */
class FakeNetwork(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val config: Config = Config(),
    seed: Long = 42,
) {
    data class Config(
        val latencyMeanMs: Long = 20,
        val latencyJitterMs: Long = 5,
        val dropProbability: Double = 0.0,
        /** 0 = unlimited. */
        val bytesPerSecond: Long = 0,
    )

    private val random = Random(seed)
    private val nodes = linkedMapOf<NodeId, FakeTransport>()
    private val dead = mutableSetOf<NodeId>()
    private val advertising = mutableSetOf<NodeId>()
    private val discovering = mutableSetOf<NodeId>()
    private val connections = mutableSetOf<Pair<NodeId, NodeId>>() // stored in both directions
    /** Multi-hop: phones advertising as relays, and which connections are hop links (both directions). */
    private val relays = mutableSetOf<NodeId>()
    private val hopLinks = mutableSetOf<Pair<NodeId, NodeId>>()
    /** Pairs of phones too far apart to hear each other (unordered). Unlike [partition], any shape of network. */
    private val farApart = mutableSetOf<Set<NodeId>>()
    private var groups: Map<NodeId, Int> = emptyMap()
    private val radioFreeAt = mutableMapOf<NodeId, Long>()

    var delivered = 0
        private set

    /** Test hook: sees every message put on the air (an eavesdropper). */
    var tap: ((from: NodeId, to: NodeId, bytes: ByteArray) -> Unit)? = null

    /** Test hook: an attacker injects raw bytes that appear to come from [from] (e.g. replaying a captured frame). */
    fun inject(from: NodeId, to: NodeId, bytes: ByteArray) {
        nodes.getValue(to).emit(Message(from, bytes))
    }

    /** Extra one-way delay on every message to or from a node (a phone further away / on a worse link). */
    private val extraLatency = mutableMapOf<NodeId, Long>()
    fun setExtraLatency(id: NodeId, ms: Long) { extraLatency[id] = ms }

    /** The node's radio is busy for [ms] (e.g. a big transfer): its outgoing messages queue up, then go out in order. */
    fun stallRadio(id: NodeId, ms: Long) {
        radioFreeAt[id] = maxOf(radioFreeAt[id] ?: 0L, clock() + ms)
    }
    var dropped = 0
        private set

    fun node(id: String): FakeTransport {
        val t = FakeTransport(NodeId(id))
        require(nodes.put(t.localId, t) == null) { "duplicate node $id" }
        return t
    }

    private val peersBeforeKill = mutableMapOf<NodeId, List<NodeId>>()

    fun kill(id: NodeId, notifyPeers: Boolean = false) {
        dead += id
        val peers = connections.filter { it.first == id }.map { it.second }
        peersBeforeKill[id] = peers
        connections.removeAll { it.first == id || it.second == id }
        hopLinks.removeAll { it.first == id || it.second == id }
        if (notifyPeers) peers.forEach { nodes[it]?.emit(Disconnected(id)) }
    }

    /**
     * Bring a killed node back (radio on again). The node itself is told its old connections are gone, like Nearby's
     * onDisconnected arriving after airplane mode is switched off, so a Worker rediscovers and rejoins on its own.
     */
    fun revive(id: NodeId) {
        dead -= id
        peersBeforeKill.remove(id)?.forEach { nodes[id]?.emit(Disconnected(it)) }
    }

    /** Nodes in [a] can no longer reach nodes in [b] (and vice versa) until [heal]. */
    fun partition(a: Set<NodeId>, b: Set<NodeId>) {
        groups = a.associateWith { 1 } + b.associateWith { 2 }
    }

    fun heal() {
        groups = emptyMap()
    }

    /** [a] and [b] are out of radio range of each other (they can still reach each other through other phones). */
    fun outOfRange(a: String, b: String) {
        farApart += setOf(NodeId(a), NodeId(b))
    }

    private fun reachable(a: NodeId, b: NodeId) =
        a !in dead && b !in dead && (groups[a] ?: 0) == (groups[b] ?: 0) && setOf(a, b) !in farApart

    private fun connected(a: NodeId, b: NodeId) = (a to b) in connections

    private fun latency(): Long {
        val j = config.latencyJitterMs
        val jitter = if (j > 0) random.nextLong(-j, j + 1) else 0
        return maxOf(0, config.latencyMeanMs + jitter)
    }

    private fun transmit(from: NodeId, to: NodeId, bytes: ByteArray) {
        tap?.invoke(from, to, bytes)
        if (!reachable(from, to) || !connected(from, to)) {
            dropped++
            return
        }
        val now = clock()
        val txMs = if (config.bytesPerSecond > 0) bytes.size * 1000L / config.bytesPerSecond else 0
        val start = maxOf(now, radioFreeAt[from] ?: 0L)
        radioFreeAt[from] = start + txMs
        val arriveAt = start + txMs + latency() + (extraLatency[from] ?: 0) + (extraLatency[to] ?: 0)
        val drop = random.nextDouble() < config.dropProbability
        scope.launch {
            delay(arriveAt - now)
            // Re-check on arrival: the receiver may have died or been partitioned while the bytes were in flight.
            if (drop || !reachable(from, to) || !connected(from, to)) {
                dropped++
                return@launch
            }
            delivered++
            nodes.getValue(to).emit(Message(from, bytes))
        }
    }

    inner class FakeTransport(override val localId: NodeId) : Transport {
        private val channel = Channel<TransportEvent>(Channel.UNLIMITED)
        override val events: Flow<TransportEvent> = channel.receiveAsFlow()

        internal fun emit(e: TransportEvent) {
            channel.trySend(e)
        }

        override suspend fun startAdvertising() {
            relays -= localId // a relay that takes over advertises as the coordinator from now on
            advertising += localId
            discovering.filter { it != localId && reachable(it, localId) }
                .forEach { nodes.getValue(it).emit(PeerFound(localId)) }
        }

        override suspend fun startRelayAdvertising() {
            if (localId in advertising) return
            relays += localId
            discovering.filter { it != localId && reachable(it, localId) }
                .forEach { nodes.getValue(it).emit(PeerFound(localId)) }
        }

        override suspend fun startDiscovery() {
            discovering += localId
            (advertising + relays).filter { it != localId && reachable(localId, it) }.forEach { emit(PeerFound(it)) }
        }

        override fun isRelay(peer: NodeId) = peer in relays && peer !in advertising
        override fun peerName(peer: NodeId) = peer.v
        override fun linkKind(peer: NodeId) = if ((localId to peer) in hopLinks) LinkKind.HOP else LinkKind.STAR

        override suspend fun connectHop(peer: NodeId) {
            if (!reachable(localId, peer)) return
            val d = latency()
            scope.launch {
                delay(d)
                if (!reachable(localId, peer)) return@launch
                connections += localId to peer
                connections += peer to localId
                hopLinks += localId to peer
                hopLinks += peer to localId
                emit(Connected(peer))
                nodes.getValue(peer).emit(Connected(localId))
            }
        }

        override suspend fun stopDiscovery() {
            discovering -= localId
        }

        override suspend fun connect(peer: NodeId) {
            if (!reachable(localId, peer)) return
            val d = latency()
            scope.launch {
                delay(d)
                if (!reachable(localId, peer)) return@launch
                connections += localId to peer
                connections += peer to localId
                emit(Connected(peer))
                nodes.getValue(peer).emit(Connected(localId))
            }
        }

        override suspend fun send(peer: NodeId, bytes: ByteArray) = transmit(localId, peer, bytes)

        override suspend fun disconnect(peer: NodeId) {
            connections -= localId to peer
            connections -= peer to localId
            nodes[peer]?.emit(Disconnected(localId))
            hopLinks -= localId to peer
            hopLinks -= peer to localId
        }
    }
}
