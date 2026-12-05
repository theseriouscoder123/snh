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
    /** Feature #9: why this phone takes no work right now (its owner's trust settings), or null. */
    val paused: String? = null,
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

/**
 * The coordinator's user closed the mesh for everyone: workers stop, delete what they hold and do NOT take over
 * (unlike a coordinator that just disappears, see Roster).
 */
@Serializable @SerialName("closed")
data object MeshClosed : MeshMessage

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

/**
 * Feature #3 (failover). Sent by the coordinator to every admitted phone once a second; doubles as the coordinator's
 * heartbeat (a phone that hears nothing for a few seconds knows the coordinator is gone). [successors] = admitted phone
 * names, best first: if the coordinator disappears, the first one still alive takes over (see Succession).
 */
@Serializable @SerialName("roster")
data class Roster(
    val term: Int,
    val coordinator: String,
    val successors: List<String>,
    /** Feature #9: phones removed by the user. A coordinator that takes over keeps them out too. */
    val banned: List<String> = emptyList(),
    /** Whether new phones need approval right now (the user can change it mid-session); a successor keeps it. */
    val requireApproval: Boolean = false,
) : MeshMessage

/**
 * A worker phone submits a job (any phone can start a job, not only the coordinator). The inputs travel in the payload
 * (see Blobs). [items] = the job's own item numbers for those inputs: after a failover the submitter resends only the
 * unfinished items, keeping their numbers, so results that workers already hold still match.
 */
@Serializable @SerialName("submit")
data class SubmitJob(val jobId: String, val stages: List<dev.snh26.mesh.job.Stage>, val items: List<Int>) : MeshMessage

/**
 * Coordinator -> submitter: item [item] of a submitted job finished on [phone]; its output is the payload. Feature #8:
 * with its timing (ms since the job started on that coordinator; startMs -1 = unknown) and why that phone got it.
 */
@Serializable @SerialName("item")
data class ItemResult(
    val jobId: String,
    val item: Int,
    val phone: String = "",
    val computeMs: Long = 0,
    val startMs: Long = -1,
    val endMs: Long = 0,
    val why: dev.snh26.mesh.Why? = null,
) : MeshMessage

/** Coordinator -> submitter: every submitted item finished (or the job failed: [error]). */
@Serializable @SerialName("finished")
data class JobFinished(val jobId: String, val error: String? = null) : MeshMessage

/**
 * Feature #5: a plugin package (the payload) shared with the mesh. Worker -> coordinator, which passes it on to every
 * other phone with [sharedBy] set to the sender's authenticated name. Every phone checks the package itself (signature,
 * sandbox rules) and asks its user: the phones it passed through are not trusted.
 */
@Serializable @SerialName("plugin")
data class PluginOffer(val sharedBy: String) : MeshMessage

/** Worker -> coordinator: the task failed on this phone (e.g. a plugin crashed or ran out of time). */
@Serializable @SerialName("failed")
data class TaskFailed(val jobId: String, val taskId: Int, val error: String) : MeshMessage

/** Feature #10 (Relay): a phone posts a check-in / SOS for the group's outbox. Worker -> coordinator. */
@Serializable @SerialName("relay_post")
data class RelayPost(val msg: dev.snh26.mesh.relay.RelayMessage) : MeshMessage

/** Coordinator -> a phone with signal: send this message as an SMS. */
@Serializable @SerialName("relay_send")
data class RelaySend(val msg: dev.snh26.mesh.relay.RelayMessage) : MeshMessage

/** That phone -> coordinator: sent ([error] null) or not. */
@Serializable @SerialName("relay_done")
data class RelayDone(val id: String, val error: String? = null) : MeshMessage

/** Coordinator -> every phone: the outbox (no phone numbers) and the group's last positions. */
@Serializable @SerialName("relay_state")
data class RelayBoard(
    val messages: List<dev.snh26.mesh.relay.RelayStatus>,
    val positions: List<dev.snh26.mesh.relay.RelayPosition>,
    /** Phones that can send texts right now (so every phone can show "texts go out via ..."). */
    val senders: List<String> = emptyList(),
) : MeshMessage

/**
 * Multi-hop: one packet of the hop layer (dev.snh26.mesh.hop), carried over this coordinator link. The packet is the
 * payload; the link's encryption protects it like any other frame.
 */
@Serializable @SerialName("hop")
data object HopCarry : MeshMessage

/** Several byte arrays in one payload: [u32 count]([u32 length][bytes])*. */
object Blobs {
    fun encode(parts: List<ByteArray>): ByteArray {
        val buf = ByteBuffer.allocate(4 + parts.sumOf { 4 + it.size }).putInt(parts.size)
        parts.forEach { buf.putInt(it.size).put(it) }
        return buf.array()
    }

    fun decode(b: ByteArray): List<ByteArray> {
        val buf = ByteBuffer.wrap(b)
        val n = buf.int
        if (n < 0 || n > b.size) throw SecurityException("bad blob count")
        return List(n) {
            val len = buf.int
            if (len < 0 || len > buf.remaining()) throw SecurityException("bad blob length")
            ByteArray(len).also { buf.get(it) }
        }
    }
}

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
