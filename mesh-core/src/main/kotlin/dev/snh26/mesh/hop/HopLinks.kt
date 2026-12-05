package dev.snh26.mesh.hop

import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.security.Role
import dev.snh26.mesh.security.SecureLink
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
import dev.snh26.mesh.transport.TransportEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The extra links of an extended-range session: every phone advertises as a relay and links to up to [maxLinks]
 * relays it can hear, so a phone out of the coordinator's range still reaches the group through a phone in between.
 * These links carry only multi-hop packets ([HopRouter]); work stays on the coordinator's links.
 *
 * Handshake (why this shape): a relay never got the coordinator's session salt, so each hop link derives its own key
 * from the pairing code and both phones' fresh nonces ([MeshSecret.hopLinkKey]):
 *   initiator -> HI [nonce I]          acceptor -> HI_BACK [nonce A]
 *   then both -> DATA(sealed "H" + own name)
 * A link counts only once the other side's sealed hello decrypts, which proves it knows the pairing code. After that
 * every packet is AES-GCM sealed with the link's key and replay window, like the coordinator links ([SecureLink]).
 *
 * Only one of two phones that hear each other opens the link (the one whose name sorts first), so pairs don't end up
 * with two links. Same threading rule as the rest of mesh-core: [scope] must be single-threaded.
 */
class HopLinks(
    private val transport: Transport,
    /** Only the events of hop links and relay advertisements (see [dev.snh26.mesh.transport.LinkMux]). */
    private val events: Flow<TransportEvent>,
    private val scope: CoroutineScope,
    private val me: String,
    private val secret: MeshSecret,
    private val router: HopRouter,
    private val log: (String) -> Unit = {},
    private val maxLinks: Int = 4,
) {
    private class Link(val peer: NodeId, val initiator: Boolean) {
        var myNonce: ByteArray = MeshSecret.randomBytes(MeshSecret.NONCE_LEN)
        var link: SecureLink? = null
        var name: String? = null
        /** Sealed frames that overtook the handshake reply (links may reorder): opened once the key exists. */
        val early = mutableListOf<ByteArray>()
    }

    private val links = mutableMapOf<NodeId, Link>()
    private val connecting = mutableSetOf<NodeId>()
    private var collector: Job? = null

    /** Neighbour names of the links that finished their handshake. */
    val neighbours: List<String> get() = links.values.mapNotNull { it.name }

    /** [advertise]: this phone is a relay (every phone but the coordinator, which already advertises). */
    fun start(advertise: Boolean) {
        collector = scope.launch {
            if (advertise) transport.startRelayAdvertising()
            transport.startDiscovery()
            events.collect { onEvent(it) }
        }
    }

    fun stop() {
        collector?.cancel()
        links.clear()
        connecting.clear()
    }

    /** The finished links as router ports. */
    fun ports(): List<HopRouter.Port> = links.values.filter { it.name != null && it.link != null }.map { l ->
        object : HopRouter.Port {
            override val key = "hop:${l.peer.v}"
            override val peer = l.name!!
            override suspend fun send(packet: ByteArray) = seal(l, byteArrayOf(PACKET) + packet)
        }
    }

    private suspend fun onEvent(e: TransportEvent) {
        when (e) {
            is TransportEvent.PeerFound -> {
                val name = transport.peerName(e.peer)
                val open = links.size + connecting.size < maxLinks && e.peer !in links && e.peer !in connecting &&
                    name != me && (name == null || name !in neighbours) && (name == null || me < name)
                if (open) {
                    connecting += e.peer
                    transport.connectHop(e.peer)
                }
            }
            is TransportEvent.Connected -> {
                val initiator = connecting.remove(e.peer)
                val l = Link(e.peer, initiator)
                links[e.peer] = l
                if (initiator) transport.send(e.peer, byteArrayOf(HI) + l.myNonce)
            }
            is TransportEvent.Disconnected -> {
                connecting -= e.peer
                links.remove(e.peer)?.name?.let { log("MESH hop_link_down peer=$it") }
            }
            is TransportEvent.PeerLost -> Unit
            is TransportEvent.Message -> onBytes(e.from, e.bytes)
        }
    }

    private suspend fun onBytes(from: NodeId, b: ByteArray) {
        val l = links[from] ?: return
        if (b.isEmpty()) return
        try {
            when (b[0]) {
                HI -> {
                    if (l.initiator || b.size != 1 + MeshSecret.NONCE_LEN) throw SecurityException("unexpected hi")
                    val theirs = b.copyOfRange(1, b.size)
                    l.link = SecureLink(secret.hopLinkKey(theirs, l.myNonce), theirs, l.myNonce, Role.WORKER)
                    transport.send(from, byteArrayOf(HI_BACK) + l.myNonce)
                    seal(l, byteArrayOf(HELLO) + me.encodeToByteArray())
                }
                HI_BACK -> {
                    if (!l.initiator || l.link != null || b.size != 1 + MeshSecret.NONCE_LEN) throw SecurityException("unexpected hi_back")
                    val theirs = b.copyOfRange(1, b.size)
                    l.link = SecureLink(secret.hopLinkKey(l.myNonce, theirs), l.myNonce, theirs, Role.COORDINATOR)
                    seal(l, byteArrayOf(HELLO) + me.encodeToByteArray())
                    val held = l.early.toList()
                    l.early.clear()
                    held.forEach { onBytes(from, it) }
                }
                DATA -> {
                    val link = l.link ?: run {
                        if (!l.initiator || l.early.size >= MAX_EARLY) throw SecurityException("data before handshake")
                        l.early += b
                        return
                    }
                    val plain = link.open(b.copyOfRange(1, b.size))
                    if (plain.isEmpty()) return
                    when (plain[0]) {
                        HELLO -> if (l.name == null) {
                            val name = plain.copyOfRange(1, plain.size).decodeToString()
                            if (name in neighbours || name == me) { // a second link to the same phone: keep the first
                                transport.disconnect(from)
                                links.remove(from)
                                return
                            }
                            l.name = name
                            log("MESH hop_link_up peer=$name initiator=${l.initiator} links=${neighbours.size}")
                        }
                        PACKET -> if (l.name != null) router.receive("hop:${from.v}", plain.copyOfRange(1, plain.size))
                    }
                }
                else -> throw SecurityException("unknown hop wire type ${b[0]}")
            }
        } catch (ex: SecurityException) {
            log("MESH hop_reject peer=${from.v} reason=${ex.message}")
            if (l.name == null) { // never proved it knows the pairing code: drop the link
                links.remove(from)
                transport.disconnect(from)
            }
        }
    }

    private suspend fun seal(l: Link, plain: ByteArray) {
        val link = l.link ?: return
        transport.send(l.peer, byteArrayOf(DATA) + link.seal(plain))
    }

    private companion object {
        // Wire types on hop links (their own link kind, so they never mix with the coordinator's Wire types).
        const val HI: Byte = 0x10
        const val HI_BACK: Byte = 0x11
        const val DATA: Byte = 0x12
        // Inside DATA.
        const val HELLO: Byte = 'H'.code.toByte()
        const val PACKET: Byte = 'P'.code.toByte()
        const val MAX_EARLY = 8
    }
}
