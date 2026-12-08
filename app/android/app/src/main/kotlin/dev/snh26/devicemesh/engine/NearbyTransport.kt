package dev.snh26.devicemesh.engine

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionType
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import dev.snh26.mesh.transport.Fragmentation
import dev.snh26.mesh.transport.LinkKind
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Reassembler
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.tasks.await

/**
 * [Transport] over Google Nearby Connections. Peer NodeIds are Nearby endpoint ids (random per session);
 * the human-readable device name travels in Hello. P2P_STAR = coordinator is the hub.
 *
 * Extended range ([extendedRange], multi-hop): P2P_CLUSTER, so every phone can both accept and open links. Names on the
 * air then carry a one-letter role before a separator: the advertisement says coordinator ("C") or relay ("R"), and a
 * connection request says what the link is for, the coordinator link ("S") or a hop link ("H"). That is how each
 * side knows which part of the mesh a link belongs to (see LinkMux).
 * Nearby callbacks arrive on the main thread; we only push them into a channel and the mesh scope consumes them.
 */
class NearbyTransport(
    context: Context,
    private val name: String,
    private val log: (String) -> Unit,
    baseStrategy: Strategy = Strategy.P2P_STAR,
    /**
     * A/B test on the phones (Phase 6 run 3b): ask Nearby not to upgrade links in ways that disturb the phone's Wi-Fi
     * (ConnectionType.NON_DISRUPTIVE). Hypothesis: it avoids the shared Wi-Fi Direct group whose re-hosting dropped
     * another phone's link. Expected cost: slower transfers. Off = Nearby's default (BALANCED).
     */
    private val nonDisruptive: Boolean = false,
    private val extendedRange: Boolean = false,
) : Transport {
    private val strategy = if (extendedRange) Strategy.P2P_CLUSTER else baseStrategy
    private val connectionType = if (nonDisruptive) ConnectionType.NON_DISRUPTIVE else ConnectionType.BALANCED
    override val localId = NodeId(name)
    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val channel = Channel<TransportEvent>(Channel.UNLIMITED)
    override val events: Flow<TransportEvent> = channel.receiveAsFlow()

    private val reassembler = Reassembler()
    private var nextMsgId = 0L
    private var discoveryStartedAt = 0L
    private val connectRequestedAt = mutableMapOf<String, Long>()
    private val endpointNames = mutableMapOf<String, String>()
    /** Extended range: endpoints advertising as relays, and links (or requests) that are hop links. */
    private val relayEndpoints = mutableSetOf<String>()
    private val hopEndpoints = mutableSetOf<String>()

    /** "R<sep>Pixel8" -> ('R', "Pixel8"); a name without a role -> (null, name). */
    private fun split(raw: String): Pair<Char?, String> =
        if (extendedRange && raw.length > 2 && raw[1] == SEP) raw[0] to raw.substring(2) else null to raw

    private fun now() = SystemClock.elapsedRealtime()
    private fun emit(e: TransportEvent) {
        channel.trySend(e)
    }
    private fun bench(metric: String, value: Long, peer: String) =
        log("BENCH spike=mesh env=real dev=$name metric=$metric value=$value peer=$peer")

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return // we only use BYTES payloads
            synchronized(reassembler) { reassembler.accept(endpointId, bytes) }?.let {
                emit(TransportEvent.Message(NodeId(endpointId), it))
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val (role, clean) = split(info.endpointName)
            endpointNames[endpointId] = clean
            // Incoming: the requester said what the link is for. Outgoing: we already know (connectHop).
            if (role == 'H' && info.isIncomingConnection) hopEndpoints += endpointId
            // Accept at the radio level; real authentication is the pairing-code HMAC on every frame.
            client.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            val peer = endpointNames[endpointId] ?: endpointId
            if (resolution.status.isSuccess) {
                connectRequestedAt.remove(endpointId)?.let { bench("connect_ms", now() - it, peer) }
                log("MESH connected endpoint=$endpointId name=$peer")
                emit(TransportEvent.Connected(NodeId(endpointId)))
            } else {
                log("MESH connect_failed endpoint=$endpointId name=$peer status=${resolution.status.statusCode}")
                emit(TransportEvent.Disconnected(NodeId(endpointId)))
            }
        }

        override fun onDisconnected(endpointId: String) {
            log("MESH disconnected endpoint=$endpointId name=${endpointNames[endpointId]}")
            synchronized(reassembler) { reassembler.drop(endpointId) }
            emit(TransportEvent.Disconnected(NodeId(endpointId)))
        }
    }

    override fun linkKind(peer: NodeId) = if (peer.v in hopEndpoints) LinkKind.HOP else LinkKind.STAR
    override fun isRelay(peer: NodeId) = peer.v in relayEndpoints
    override fun peerName(peer: NodeId): String? = endpointNames[peer.v]

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId != SERVICE_ID) return
            val (role, clean) = split(info.endpointName)
            endpointNames[endpointId] = clean
            if (role == 'R') relayEndpoints += endpointId else relayEndpoints -= endpointId
            bench("discovery_ms", now() - discoveryStartedAt, info.endpointName)
            log("MESH found endpoint=$endpointId name=${info.endpointName}")
            emit(TransportEvent.PeerFound(NodeId(endpointId)))
        }

        override fun onEndpointLost(endpointId: String) {
            log("MESH lost endpoint=$endpointId")
            emit(TransportEvent.PeerLost(NodeId(endpointId)))
        }
    }

    override suspend fun startAdvertising() = advertise('C')

    /** Extended range: every phone but the coordinator advertises as a relay. */
    override suspend fun startRelayAdvertising() {
        if (extendedRange) advertise('R')
    }

    private suspend fun advertise(role: Char) {
        // One advertisement per phone: a relay that takes over re-advertises as the coordinator.
        client.stopAdvertising()
        val onAir = if (extendedRange) "$role$SEP$name" else name
        client.startAdvertising(onAir, SERVICE_ID, lifecycle,
            AdvertisingOptions.Builder().setStrategy(strategy).setConnectionType(connectionType).build()).await()
        log("MESH advertising name=$name role=$role extended_range=$extendedRange non_disruptive=$nonDisruptive")
    }

    override suspend fun startDiscovery() {
        client.stopDiscovery() // also used for rejoin: restarting makes Nearby report already-seen endpoints again
        discoveryStartedAt = now()
        client.startDiscovery(SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(strategy).build()).await()
        log("MESH discovering name=$name")
    }

    override suspend fun stopDiscovery() {
        client.stopDiscovery()
        log("MESH discovery_stopped name=$name")
    }

    override suspend fun connect(peer: NodeId) = request(peer, 'S')

    override suspend fun connectHop(peer: NodeId) {
        hopEndpoints += peer.v // known before Connected, so even a failed request goes to the hop side
        request(peer, 'H')
    }

    private suspend fun request(peer: NodeId, purpose: Char) {
        connectRequestedAt[peer.v] = now()
        try {
            val onAir = if (extendedRange) "$purpose$SEP$name" else name
            client.requestConnection(onAir, peer.v, lifecycle, ConnectionOptions.Builder().setConnectionType(connectionType).build()).await()
        } catch (e: Exception) {
            log("MESH request_failed endpoint=${peer.v} purpose=$purpose error=${e.message}")
            emit(TransportEvent.Disconnected(peer)) // lets the worker try again on the next PeerFound
        }
    }

    override suspend fun send(peer: NodeId, bytes: ByteArray) {
        val id = synchronized(this) { nextMsgId++ }
        for (fragment in Fragmentation.split(id, bytes, ConnectionsClient.MAX_BYTES_DATA_SIZE)) {
            client.sendPayload(peer.v, Payload.fromBytes(fragment))
        }
    }

    override suspend fun disconnect(peer: NodeId) {
        client.disconnectFromEndpoint(peer.v)
        emit(TransportEvent.Disconnected(peer)) // Nearby doesn't call onDisconnected for our own disconnects
    }

    fun stop() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    companion object {
        const val SERVICE_ID = "dev.snh26.mesh"
        /** Between the role letter and the name on the air (a control character nobody types in a phone name). */
        private const val SEP = ''
    }
}
