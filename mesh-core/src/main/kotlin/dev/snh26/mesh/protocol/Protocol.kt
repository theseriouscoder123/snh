package dev.snh26.mesh.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class Capabilities(
    val cpuCores: Int,
    val ramMb: Long,
    val hasCamera: Boolean,
    val hasMic: Boolean,
    val batteryPct: Int,
    val charging: Boolean,
    val netType: String,
    /** Task kinds this phone can run right now (see TaskKinds). Sent in every heartbeat, so it can change live. */
    val kinds: List<String> = listOf("hash"),
)

@Serializable
sealed interface MeshMessage

@Serializable @SerialName("hello")
data class Hello(val node: String, val caps: Capabilities) : MeshMessage

/** Carries capabilities too, so the registry stays fresh and a node whose Hello was lost still registers. */
@Serializable @SerialName("hb")
data class Heartbeat(val seq: Long, val caps: Capabilities) : MeshMessage

/** The tile bytes travel in the frame payload, not in JSON (JSON would bloat binary data ~3-4x). */
@Serializable @SerialName("assign")
data class TaskAssign(val jobId: String, val taskId: Int, val attempt: Int, val kind: String = "hash") : MeshMessage

/** [computeMs] = pure compute time measured on the worker; the scheduler uses it to learn each phone's speed. */
@Serializable @SerialName("result")
data class TaskResult(val jobId: String, val taskId: Int, val computeMs: Long = 0) : MeshMessage

/** Another copy of this task already finished (tail re-execution): skip it if it hasn't started yet. */
@Serializable @SerialName("cancel")
data class TaskCancel(val jobId: String, val taskId: Int) : MeshMessage

/** Link benchmark: coordinator sends Ping (optionally with a payload of N bytes), worker answers Pong with no payload. */
@Serializable @SerialName("ping")
data class Ping(val seq: Long) : MeshMessage

@Serializable @SerialName("pong")
data class Pong(val seq: Long) : MeshMessage

class Frame(val message: MeshMessage, val payload: ByteArray = ByteArray(0))

/**
 * Wire format: [32-byte HMAC-SHA256][u32 header length][JSON header][raw payload].
 * The HMAC key comes from a pairing code shown on the coordinator, so only phones that typed the code can join
 * or inject messages. Spike-level security: authenticity + integrity, NOT confidentiality and no replay protection.
 * (Nearby Connections already encrypts the link; the plan for real use is an authenticated key exchange.)
 */
class FrameCodec(private val key: ByteArray) {
    private val json = Json { classDiscriminator = "t" }

    fun encode(frame: Frame): ByteArray {
        val header = json.encodeToString(MeshMessage.serializer(), frame.message).encodeToByteArray()
        val body = ByteBuffer.allocate(4 + header.size + frame.payload.size)
            .putInt(header.size).put(header).put(frame.payload).array()
        return mac(body) + body
    }

    /** @throws SecurityException if the frame is malformed or the MAC doesn't match. */
    fun decode(bytes: ByteArray): Frame {
        if (bytes.size < MAC_LEN + 4) throw SecurityException("frame too short")
        val body = bytes.copyOfRange(MAC_LEN, bytes.size)
        // Constant-time compare so timing doesn't leak how many MAC bytes matched.
        if (!MessageDigest.isEqual(mac(body), bytes.copyOfRange(0, MAC_LEN))) throw SecurityException("bad MAC")
        val buf = ByteBuffer.wrap(body)
        val headerLen = buf.int
        if (headerLen < 0 || headerLen > buf.remaining()) throw SecurityException("bad header length")
        val header = ByteArray(headerLen).also { buf.get(it) }
        val payload = ByteArray(buf.remaining()).also { buf.get(it) }
        return Frame(json.decodeFromString(MeshMessage.serializer(), header.decodeToString()), payload)
    }

    private fun mac(body: ByteArray): ByteArray =
        Mac.getInstance(ALG).apply { init(SecretKeySpec(key, ALG)) }.doFinal(body)

    companion object {
        const val MAC_LEN = 32
        private const val ALG = "HmacSHA256"

        /** PBKDF2 slows down brute-forcing a short pairing code. Salt is fixed: fine for a spike, noted as a limit. */
        fun keyFromPairingCode(code: String): ByteArray =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(code.toCharArray(), "snh26-mesh-v1".toByteArray(), 10_000, 256))
                .encoded
    }
}
