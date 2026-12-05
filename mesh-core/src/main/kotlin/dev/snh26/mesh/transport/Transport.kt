package dev.snh26.mesh.transport

import kotlinx.coroutines.flow.Flow

@JvmInline
value class NodeId(val v: String) {
    override fun toString() = v
}

sealed interface TransportEvent {
    data class PeerFound(val peer: NodeId) : TransportEvent
    data class PeerLost(val peer: NodeId) : TransportEvent
    data class Connected(val peer: NodeId) : TransportEvent
    data class Disconnected(val peer: NodeId) : TransportEvent
    class Message(val from: NodeId, val bytes: ByteArray) : TransportEvent
}

/**
 * Everything the mesh logic knows about the network. FakeNetwork implements it for JVM tests,
 * NearbyTransport (mesh-app) implements it over Google Nearby Connections. Keeping the mesh logic behind
 * this interface is what lets the same Coordinator/Worker code run in tests and on real phones.
 */
interface Transport {
    val localId: NodeId
    val events: Flow<TransportEvent>
    suspend fun startAdvertising()
    suspend fun startDiscovery()
    /** Workers stop scanning once connected: discovery shares the radio and degrades live links (seen on real phones). */
    suspend fun stopDiscovery() {}
    suspend fun connect(peer: NodeId)
    suspend fun send(peer: NodeId, bytes: ByteArray)
    suspend fun disconnect(peer: NodeId)

    // ---- Multi-hop ("extended range" sessions, see dev.snh26.mesh.hop). Defaults: a plain star transport. ----

    /** What a link is for: the mesh's own coordinator link ([LinkKind.STAR]) or an extra neighbour link for hops. */
    fun linkKind(peer: NodeId): LinkKind = LinkKind.STAR

    /** A discovered peer advertises as a relay (any phone in an extended-range session), not as the coordinator. */
    fun isRelay(peer: NodeId): Boolean = false

    /** The name a discovered or connected peer advertises (for tie-breaks and display); null if unknown. */
    fun peerName(peer: NodeId): String? = null

    /** Opens a hop link (not a coordinator link) to a relay. */
    suspend fun connectHop(peer: NodeId) {}

    /** Advertises this phone as a relay, so phones out of the coordinator's range can link to it. */
    suspend fun startRelayAdvertising() {}
}

enum class LinkKind { STAR, HOP }
