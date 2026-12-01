package dev.snh26.mesh

import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.TaskAssign
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FrameCodecTest {
    private val codec = FrameCodec(FrameCodec.keyFromPairingCode("482913"))

    @Test
    fun roundTripKeepsHeaderAndBinaryPayload() {
        val payload = ByteArray(1000) { it.toByte() }
        val back = codec.decode(codec.encode(Frame(TaskAssign("j", 3, 1), payload)))
        assertEquals(TaskAssign("j", 3, 1), back.message)
        assertContentEquals(payload, back.payload)
    }

    @Test
    fun tamperedByteIsRejected() {
        val bytes = codec.encode(Frame(TaskAssign("j", 3, 1), ByteArray(10)))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        assertFailsWith<SecurityException> { codec.decode(bytes) }
    }

    @Test
    fun differentPairingCodeIsRejected() {
        val other = FrameCodec(FrameCodec.keyFromPairingCode("111111"))
        assertFailsWith<SecurityException> { codec.decode(other.encode(Frame(TaskAssign("j", 0, 1)))) }
    }

    @Test
    fun garbageIsRejected() {
        assertFailsWith<SecurityException> { codec.decode(ByteArray(5)) }
    }
}
