package dev.snh26.mesh.hop

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * Multi-hop messages: group chat, files and SOS that reach every phone in the group, including phones out of radio
 * range of the coordinator, by hopping phone to phone.
 *
 * Routing is controlled flooding, the simplest scheme that needs no map of the network (which changes as people move):
 * every phone passes each new packet on to all its neighbours except the one it came from, once. Three rules stop it
 * from going round in circles: every packet has a unique [HopHeader.id] that each phone remembers (a second copy is
 * dropped), a hop limit ([HopHeader.ttl], one less at every hop) and the list of phones it went through
 * ([HopHeader.path]), which are never sent it again.
 *
 * Every phone also floods a small "here" packet every few seconds, so each phone knows who is reachable, how many hops
 * away and through which neighbour ([reachable]).
 *
 * Neighbours ([Port]) are whatever links this phone has: its encrypted link to the coordinator (or, on the coordinator,
 * to each admitted phone) and the extra encrypted hop links between relays ([HopLinks]). Every link is encrypted and
 * authenticated with a key from the group's pairing code, so only group members can send or relay packets.
 */
@Serializable
data class HopHeader(
    val id: String,
    /** The phone that wrote it (its name in the group). */
    val origin: String,
    /** What it is: [HopKinds]. */
    val kind: String,
    /** One phone's name, or null for everyone. */
    val to: String? = null,
    /** Hops it may still make. */
    val ttl: Int,
    /** Phones it went through, starting with [origin]. */
    val path: List<String>,
    /** When it was written, on the origin's wall clock (ms), for display. */
    val at: Long = 0,
    /** Small fields (file name, size, mime type...). Big content goes in the payload. */
    val meta: Map<String, String> = emptyMap(),
)

object HopKinds {
    const val HERE = "here"
    const val CHAT = "chat"
    const val FILE = "file"
    /** A check-in or SOS for the group's Relay outbox (the coordinator posts it; a phone with signal texts it). */
    const val RELAY = "relay"
}

/** [u32 header length][JSON header][payload]. Encrypted per link by whoever sends it (see [HopLinks]). */
object HopCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(h: HopHeader, payload: ByteArray): ByteArray {
        val head = json.encodeToString(HopHeader.serializer(), h).encodeToByteArray()
        return ByteBuffer.allocate(4 + head.size + payload.size).putInt(head.size).put(head).put(payload).array()
    }

    /** @throws IllegalArgumentException if malformed. */
    fun decode(b: ByteArray): Pair<HopHeader, ByteArray> {
        require(b.size >= 4) { "too short" }
        val buf = ByteBuffer.wrap(b)
        val n = buf.int
        require(n in 1..buf.remaining()) { "bad header length" }
        val head = ByteArray(n).also { buf.get(it) }
        val payload = ByteArray(buf.remaining()).also { buf.get(it) }
        return json.decodeFromString(HopHeader.serializer(), head.decodeToString()) to payload
    }
}

class HopRouter(
    /** This phone's name in the group. */
    private val me: String,
    /** Mesh clock (ms), for the reachability table. */
    private val clock: () -> Long,
    /** Wall clock (ms), stamped on packets this phone writes. */
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    val maxHops: Int = DEFAULT_MAX_HOPS,
    random: Random = Random.Default,
) {
    /** A neighbour link. [key] is unique per link; [peer] is the neighbour's name. */
    interface Port {
        val key: String
        val peer: String
        suspend fun send(packet: ByteArray)
    }

    /** Where this phone's neighbours come from (asked at every send, since links come and go). */
    var ports: () -> List<Port> = { emptyList() }

    /** A packet for this phone (addressed to it or to everyone), with the number of hops it made to get here. */
    var onDeliver: (header: HopHeader, payload: ByteArray, hops: Int) -> Unit = { _, _, _ -> }

    /** Someone reachable, [hops] links away, the last of them through neighbour [via]. */
    data class Reach(val name: String, val hops: Int, val via: String, val lastSeen: Long, val role: String?)

    private val reach = mutableMapOf<String, Reach>()
    private val seen = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > SEEN_CAP
    }
    private val idPrefix = "$me-${random.nextInt(0, Int.MAX_VALUE).toString(36)}"
    private var seq = 0L

    var forwarded = 0L
        private set
    var duplicates = 0L
        private set

    /** Writes a packet from this phone and sends it to every neighbour. Returns its header. */
    suspend fun send(kind: String, payload: ByteArray = ByteArray(0), to: String? = null, meta: Map<String, String> = emptyMap()): HopHeader {
        val h = HopHeader("$idPrefix-${seq++}", me, kind, to, maxHops, listOf(me), wallClock(), meta)
        seen[h.id] = Unit
        val bytes = HopCodec.encode(h, payload)
        ports().forEach { runCatching { it.send(bytes) } }
        return h
    }

    /** The "here" beacon: lets every phone know this one is reachable (and as what: coordinator, worker, relay). */
    suspend fun beacon(role: String) = send(HopKinds.HERE, meta = mapOf("role" to role))

    /** A packet arrived from neighbour link [fromKey] (already decrypted and authenticated by that link). */
    suspend fun receive(fromKey: String, bytes: ByteArray) {
        val (h, payload) = try {
            HopCodec.decode(bytes)
        } catch (e: Exception) {
            log("MESH hop_bad_packet from=$fromKey")
            return
        }
        if (h.id in seen) {
            duplicates++
            return
        }
        seen[h.id] = Unit
        if (me in h.path || h.path.isEmpty() || h.path.first() != h.origin || h.ttl < 1 || h.ttl > maxHops) return
        val hops = h.path.size
        val via = ports().firstOrNull { it.key == fromKey }?.peer ?: h.path.last()
        val old = reach[h.origin]
        // Keep the shortest route; a fresher packet over a longer route replaces it only once the old one went stale.
        if (old == null || hops <= old.hops || clock() - old.lastSeen > STALE_MS) {
            reach[h.origin] = Reach(h.origin, hops, via, clock(), h.meta["role"] ?: old?.role)
        } else {
            reach[h.origin] = old.copy(lastSeen = clock(), role = h.meta["role"] ?: old.role)
        }
        if (h.to == null || h.to == me) onDeliver(h, payload, hops)
        if (h.to == me || h.ttl <= 1) return
        val next = h.copy(ttl = h.ttl - 1, path = h.path + me)
        val out = ports().filter { it.key != fromKey && it.peer !in next.path }
        if (out.isEmpty()) return
        val fwd = HopCodec.encode(next, payload)
        out.forEach { runCatching { it.send(fwd) } }
        forwarded++
    }

    /** Phones heard from recently (not this one), nearest first. */
    fun reachable(): List<Reach> {
        val now = clock()
        reach.values.removeAll { now - it.lastSeen > GONE_MS }
        return reach.values.sortedWith(compareBy({ it.hops }, { it.name }))
    }

    companion object {
        /** Enough for a camp or a building: 6 phones in a line, each in range only of the next. */
        const val DEFAULT_MAX_HOPS = 6
        const val BEACON_MS = 5_000L
        /** A route not refreshed for this long may be replaced by a longer one (the shorter path broke). */
        const val STALE_MS = 12_000L
        /** Not heard from for this long: no longer listed as reachable. */
        const val GONE_MS = 20_000L
        private const val SEEN_CAP = 4_096
    }
}
