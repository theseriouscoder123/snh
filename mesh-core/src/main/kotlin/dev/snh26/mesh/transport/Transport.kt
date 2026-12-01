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
}
