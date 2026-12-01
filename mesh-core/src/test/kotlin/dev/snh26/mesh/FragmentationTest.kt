package dev.snh26.mesh

import dev.snh26.mesh.transport.Fragmentation
import dev.snh26.mesh.transport.Reassembler
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FragmentationTest {
    private val max = 32 * 1024

    @Test
    fun oneMegabyteRoundTripsOutOfOrder() {
        val msg = Random(3).nextBytes(1024 * 1024)
        val frags = Fragmentation.split(7, msg, max)
        assertEquals(33, frags.size)
        frags.forEach { assertEquals(true, it.size <= max) }

        val r = Reassembler()
        val shuffled = frags.shuffled(Random(1))
        shuffled.dropLast(1).forEach { assertNull(r.accept("A", it)) }
        assertContentEquals(msg, r.accept("A", shuffled.last()))
    }

    @Test
    fun smallAndEmptyMessagesAreSingleFragments() {
        val r = Reassembler()
        assertContentEquals(byteArrayOf(1, 2), r.accept("A", Fragmentation.split(1, byteArrayOf(1, 2), max).single()))
        assertContentEquals(ByteArray(0), r.accept("A", Fragmentation.split(2, ByteArray(0), max).single()))
    }

    @Test
    fun interleavedPeersWithSameMsgIdDontMix() {
        val a = Random(4).nextBytes(100_000)
        val b = Random(5).nextBytes(100_000)
        val fa = Fragmentation.split(1, a, max)
        val fb = Fragmentation.split(1, b, max)
        val r = Reassembler()
        var outA: ByteArray? = null
        var outB: ByteArray? = null
        fa.indices.forEach { i ->
            r.accept("A", fa[i])?.let { outA = it }
            r.accept("B", fb[i])?.let { outB = it }
        }
        assertContentEquals(a, outA)
        assertContentEquals(b, outB)
    }

    @Test
    fun droppedPeerLosesPartialMessage() {
        val frags = Fragmentation.split(9, ByteArray(100_000), max)
        val r = Reassembler()
        assertNull(r.accept("A", frags[0]))
        r.drop("A")
        frags.drop(1).forEach { assertNull(r.accept("A", it)) } // fragment 0 is gone, so it never completes
    }
}
