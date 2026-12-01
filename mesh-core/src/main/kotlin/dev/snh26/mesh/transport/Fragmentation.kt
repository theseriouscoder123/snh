package dev.snh26.mesh.transport

import java.nio.ByteBuffer

/**
 * Nearby Connections BYTES payloads are capped (ConnectionsClient.MAX_BYTES_DATA_SIZE, 32 KB), but tiles are
 * 64 KB and the throughput test sends 1 MB. So a real transport splits each message into fragments:
 * [msgId: 8 bytes][index: 2][count: 2][data]. Lives in mesh-core so it is unit-tested on the JVM.
 */
object Fragmentation {
    const val HEADER = 12

    fun split(msgId: Long, bytes: ByteArray, maxFragmentSize: Int): List<ByteArray> {
        val chunk = maxFragmentSize - HEADER
        require(chunk > 0)
        val count = maxOf(1, (bytes.size + chunk - 1) / chunk)
        require(count <= 0xFFFF) { "message too large: ${bytes.size} bytes" }
        return (0 until count).map { i ->
            val from = i * chunk
            val to = minOf(bytes.size, from + chunk)
            ByteBuffer.allocate(HEADER + (to - from))
                .putLong(msgId).putShort(i.toShort()).putShort(count.toShort())
                .put(bytes, from, to - from).array()
        }
    }
}

/** Rebuilds messages per peer. Order-independent; incomplete messages are evicted oldest-first beyond [maxPartial]. */
class Reassembler(private val maxPartial: Int = 64) {
    private val partial = LinkedHashMap<Pair<String, Long>, Array<ByteArray?>>()

    /** Returns the full message once its last fragment arrives, otherwise null. */
    fun accept(peer: String, fragment: ByteArray): ByteArray? {
        if (fragment.size < Fragmentation.HEADER) return null
        val buf = ByteBuffer.wrap(fragment)
        val msgId = buf.long
        val index = buf.short.toInt() and 0xFFFF
        val count = buf.short.toInt() and 0xFFFF
        if (count == 0 || index >= count) return null
        val data = ByteArray(buf.remaining()).also { buf.get(it) }
        if (count == 1) return data

        val key = peer to msgId
        val parts = partial.getOrPut(key) { arrayOfNulls(count) }
        if (parts.size != count) return null
        parts[index] = data
        if (parts.any { it == null }) {
            while (partial.size > maxPartial) partial.remove(partial.keys.first())
            return null
        }
        partial.remove(key)
        val out = ByteArray(parts.sumOf { it!!.size })
        var pos = 0
        parts.forEach { p -> p!!.copyInto(out, pos); pos += p.size }
        return out
    }

    /** Call on disconnect: half-received messages from that peer can never complete. */
    fun drop(peer: String) {
        partial.keys.removeAll { it.first == peer }
    }
}
