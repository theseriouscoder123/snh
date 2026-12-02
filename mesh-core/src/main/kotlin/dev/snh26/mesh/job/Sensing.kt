package dev.snh26.mesh.job

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import kotlin.math.roundToLong

/**
 * Feature #6: the phones' sensors and cameras as one shared instrument.
 *
 * - Room snapshot: every phone reads its own noise level, light, motion and battery at the same time (a survey job,
 *   see Coordinator.survey), so you can see the whole room at once: which corner is loud, dark, or shaking.
 * - Remote camera: take a photo with another phone's camera (e.g. one propped up facing the door).
 * - Synced capture: every camera phone takes a photo at the same moment. Each phone is told to wait
 *   (lead − its one-way delay), so the photos line up even though the commands arrive at different times.
 *
 * Android reads the actual sensors; this file holds the data formats and the logic tested on the JVM.
 */
object Sensing {
    const val SENSE = "sense"
    const val CAMERA = "camera"

    /** Read the sensors for [durationMs] (averaging out a single bang or flicker). */
    @Serializable
    data class SenseRequest(val durationMs: Long = 2_000)

    /**
     * One phone's reading. Null = this phone has no such sensor (or no permission).
     * [noiseDbfs]: microphone level in dB relative to full scale (0 = loudest possible, about -90 = silence). Phone mics
     * are not calibrated, so it compares places, not absolute loudness.
     * [motion]: how much the phone is shaking (standard deviation of acceleration, m/s²); about 0 when lying still.
     */
    @Serializable
    data class SenseReading(
        val noiseDbfs: Double? = null,
        val lux: Double? = null,
        val motion: Double? = null,
        val batteryPct: Int? = null,
        val charging: Boolean? = null,
        val sampledMs: Long = 0,
        val error: String? = null,
    )

    /**
     * Take one photo. [delayMs]: wait this long after the command arrives (synced capture), measured from arrival.
     * The photo is scaled down to [maxSide] pixels so it crosses the mesh quickly.
     */
    @Serializable
    data class CaptureRequest(val delayMs: Long = 0, val maxSide: Int = 1024, val jpegQuality: Int = 80)

    /**
     * What came back with the photo. [lateMs] > 0: the camera wasn't ready when the moment came (e.g. it took longer to
     * open than the delay allowed), so this photo was taken that much after the agreed moment.
     */
    @Serializable
    data class CaptureInfo(
        val width: Int = 0,
        val height: Int = 0,
        val openMs: Long = 0,
        val lateMs: Long = 0,
        val error: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun encodeSense(r: SenseRequest) = json.encodeToString(SenseRequest.serializer(), r).encodeToByteArray()
    fun decodeSense(b: ByteArray) = json.decodeFromString(SenseRequest.serializer(), b.decodeToString())
    fun encodeReading(r: SenseReading) = json.encodeToString(SenseReading.serializer(), r).encodeToByteArray()
    fun decodeReading(b: ByteArray) = json.decodeFromString(SenseReading.serializer(), b.decodeToString())
    fun encodeCapture(r: CaptureRequest) = json.encodeToString(CaptureRequest.serializer(), r).encodeToByteArray()
    fun decodeCapture(b: ByteArray) = json.decodeFromString(CaptureRequest.serializer(), b.decodeToString())

    /** Photo result: [u32 header length][CaptureInfo JSON][JPEG bytes]. */
    fun encodePhoto(info: CaptureInfo, jpeg: ByteArray): ByteArray {
        val h = json.encodeToString(CaptureInfo.serializer(), info).encodeToByteArray()
        return ByteBuffer.allocate(4 + h.size + jpeg.size).putInt(h.size).put(h).put(jpeg).array()
    }

    fun decodePhoto(b: ByteArray): Pair<CaptureInfo, ByteArray> {
        val buf = ByteBuffer.wrap(b)
        val n = buf.int
        require(n in 0..buf.remaining()) { "bad photo frame" }
        val h = ByteArray(n).also { buf.get(it) }
        return json.decodeFromString(CaptureInfo.serializer(), h.decodeToString()) to ByteArray(buf.remaining()).also { buf.get(it) }
    }

    /**
     * Synced capture: how long each phone should wait after its command arrives so that all photos are taken
     * [leadMs] after the coordinator sends the commands. A command takes about half the round trip to arrive, so a
     * phone with a slower link waits less. Unknown round trip (no answer to the ping) = assume 0. Never negative.
     */
    fun syncDelays(rttMs: Map<String, Long?>, leadMs: Long): Map<String, Long> =
        rttMs.mapValues { (_, rtt) -> (leadMs - (rtt ?: 0) / 2.0).roundToLong().coerceAtLeast(0) }

    /** One-line findings for the room snapshot, e.g. "Loudest: A31 (-31 dBFS) · Darkest: M04 (3 lux)". */
    fun summary(readings: Map<String, SenseReading?>): List<String> {
        val ok = readings.filterValues { it != null && it.error == null }.mapValues { it.value!! }
        val out = mutableListOf<String>()
        ok.filterValues { it.noiseDbfs != null }.let { m ->
            if (m.size >= 2) {
                val loud = m.maxBy { it.value.noiseDbfs!! }
                val quiet = m.minBy { it.value.noiseDbfs!! }
                if (loud.value.noiseDbfs!!.roundToLong() == quiet.value.noiseDbfs!!.roundToLong()) {
                    out += "Noise: the same everywhere (${loud.value.noiseDbfs!!.roundToLong()} dBFS)"
                } else out += "Loudest: ${loud.key} (${loud.value.noiseDbfs!!.roundToLong()} dBFS), quietest: ${quiet.key} (${quiet.value.noiseDbfs!!.roundToLong()} dBFS)"
            }
        }
        ok.filterValues { it.lux != null }.let { m ->
            if (m.size >= 2) {
                val dark = m.minBy { it.value.lux!! }
                val bright = m.maxBy { it.value.lux!! }
                if (dark.value.lux!!.roundToLong() == bright.value.lux!!.roundToLong()) {
                    out += "Light: the same everywhere (${dark.value.lux!!.roundToLong()} lux)"
                } else out += "Darkest: ${dark.key} (${dark.value.lux!!.roundToLong()} lux), brightest: ${bright.key} (${bright.value.lux!!.roundToLong()} lux)"
            }
        }
        val moving = ok.filterValues { (it.motion ?: 0.0) >= MOVING }.keys
        if (ok.values.any { it.motion != null }) {
            out += if (moving.isEmpty()) "No phone is moving" else "Moving: ${moving.joinToString(", ")}"
        }
        ok.filterValues { it.batteryPct != null && it.charging != true }.minByOrNull { it.value.batteryPct!! }?.let {
            if (it.value.batteryPct!! <= LOW_BATTERY) out += "Low battery: ${it.key} (${it.value.batteryPct}%)"
        }
        val missing = readings.filterValues { it == null }.keys
        if (missing.isNotEmpty()) out += "No answer from: ${missing.joinToString(", ")}"
        return out
    }

    /** Above this shaking (m/s² standard deviation) a phone counts as moving; hand-held is ~0.1–0.5, lying still ~0.01. */
    const val MOVING = 0.15
    const val LOW_BATTERY = 20

    // ---- Executor wrappers: Android passes in the real sensor reader / camera ----

    fun senseExecutor(read: suspend (SenseRequest) -> SenseReading, clock: () -> Long) = TaskExecutor { input ->
        val req = decodeSense(input)
        val t0 = clock()
        val r = try {
            read(req)
        } catch (e: Exception) {
            SenseReading(error = e.message ?: e.javaClass.simpleName)
        }
        encodeReading(r.copy(sampledMs = clock() - t0))
    }

    fun cameraExecutor(capture: suspend (CaptureRequest) -> Pair<CaptureInfo, ByteArray>) = TaskExecutor { input ->
        val req = decodeCapture(input)
        val (info, jpeg) = try {
            capture(req)
        } catch (e: Exception) {
            CaptureInfo(error = e.message ?: e.javaClass.simpleName) to ByteArray(0)
        }
        encodePhoto(info, jpeg)
    }
}
