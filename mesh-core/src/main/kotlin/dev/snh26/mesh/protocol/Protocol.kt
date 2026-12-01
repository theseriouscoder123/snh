package dev.snh26.mesh.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer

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
data class Heartbeat(val seq: Long, val caps: Capabilities, val welcomed: Boolean = true) : MeshMessage

/** The coordinator admitted this phone (after approval, if required). [welcomed]=false in heartbeats makes it resend. */
@Serializable @SerialName("welcome")
data object Welcome : MeshMessage

/** The coordinator's user declined this phone. The worker stops trying to join. */
@Serializable @SerialName("denied")
data object Denied : MeshMessage

/** Data minimisation: the job is finished, so workers delete any cached results of it. */
@Serializable @SerialName("jobdone")
data class JobDone(val jobId: String) : MeshMessage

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
 * Plain serialisation of a frame: [u32 header length][JSON header][raw payload].
 * Security is NOT here: every encoded frame is sealed by a per-link [dev.snh26.mesh.security.SecureLink]
 * (AES-GCM + replay window) before it touches the radio.
 */
object FrameCodec {
    private val json = Json { classDiscriminator = "t" }

    fun encode(frame: Frame): ByteArray {
        val header = json.encodeToString(MeshMessage.serializer(), frame.message).encodeToByteArray()
        return ByteBuffer.allocate(4 + header.size + frame.payload.size)
            .putInt(header.size).put(header).put(frame.payload).array()
    }

    /** @throws SecurityException if the frame is malformed. */
    fun decode(bytes: ByteArray): Frame {
        if (bytes.size < 4) throw SecurityException("frame too short")
        val buf = ByteBuffer.wrap(bytes)
        val headerLen = buf.int
        if (headerLen < 0 || headerLen > buf.remaining()) throw SecurityException("bad header length")
        val header = ByteArray(headerLen).also { buf.get(it) }
        val payload = ByteArray(buf.remaining()).also { buf.get(it) }
        val message = try {
            json.decodeFromString(MeshMessage.serializer(), header.decodeToString())
        } catch (e: Exception) {
            throw SecurityException("bad header: ${e.message}")
        }
        return Frame(message, payload)
    }
}
