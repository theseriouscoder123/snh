package dev.snh26.mesh.sync

import dev.snh26.mesh.hop.HopHeader
import dev.snh26.mesh.hop.HopRouter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Synced speakers: packet kinds on the multi-hop layer. */
object SpeakerKinds {
    /** Clock question / answer between a phone and the coordinator. */
    const val TIME_Q = "time?"
    const val TIME_A = "time!"
    /** The audio file, sent once to every phone before it plays. */
    const val TRACK = "track"
    /** "Start track X at coordinator time T from position P" (a [PlayPlan]). */
    const val PLAY = "play"
    const val STOP = "stop"
    /** A phone's own report to the coordinator: how far its player is from where it should be. */
    const val STAT = "spk"

    val ALL = setOf(TIME_Q, TIME_A, TRACK, PLAY, STOP, STAT)
}

/**
 * How far this phone's clock is from the coordinator's (Cristian's algorithm). For one question and answer:
 *   t0 = my clock when I asked, t1 = coordinator's clock when it answered, t2 = my clock when the answer came.
 *   offset = t1 - (t0 + t2) / 2     (coordinator time = my time + offset)
 * assuming the way there took as long as the way back. The error is at most half the round trip (t2 - t0), so of the
 * recent samples we keep the one with the shortest round trip: it is the most accurate.
 */
class ClockSync(private val keep: Int = 8) {
    data class Sample(val offsetMs: Long, val rttMs: Long) {
        /** The most this estimate can be off by. */
        val errorBoundMs get() = (rttMs + 1) / 2
    }

    private val samples = ArrayDeque<Sample>()

    fun add(t0: Long, t1: Long, t2: Long): Sample? {
        if (t2 < t0) return null
        val s = Sample(t1 - (t0 + t2) / 2, t2 - t0)
        samples.addLast(s)
        while (samples.size > keep) samples.removeFirst()
        return s
    }

    val best: Sample? get() = samples.minByOrNull { it.rttMs }
    val count get() = samples.size

    fun clear() = samples.clear()

    /** The coordinator's clock now, by this phone's clock [localMs]; null before the first sample. */
    fun toCoordinator(localMs: Long): Long? = best?.let { localMs + it.offsetMs }

    fun toLocal(coordinatorMs: Long): Long? = best?.let { coordinatorMs - it.offsetMs }
}

/**
 * A play command: track [trackId] ([durationMs] long) starts at [startAtMs] on the COORDINATOR's clock, from
 * [fromMs] into the track. Each phone turns that into its own clock with [ClockSync], so all of them start together
 * and keep checking where their player should be ([positionAt]).
 */
data class PlayPlan(val trackId: String, val startAtMs: Long, val fromMs: Long, val durationMs: Long, val loop: Boolean) {
    fun meta(): Map<String, String> = mapOf(
        "track" to trackId, "startAt" to "$startAtMs", "from" to "$fromMs", "duration" to "$durationMs", "loop" to "$loop",
    )

    /** Where in the track the player should be at coordinator time [coordinatorNowMs]; null when it hasn't started or has ended. */
    fun positionAt(coordinatorNowMs: Long): Long? {
        val p = fromMs + (coordinatorNowMs - startAtMs)
        return when {
            coordinatorNowMs < startAtMs -> null
            loop && durationMs > 0 -> p % durationMs
            p >= durationMs -> null
            else -> p
        }
    }

    companion object {
        fun from(meta: Map<String, String>): PlayPlan? = runCatching {
            PlayPlan(meta.getValue("track"), meta.getValue("startAt").toLong(), meta.getValue("from").toLong(),
                meta.getValue("duration").toLong(), meta["loop"].toBoolean())
        }.getOrNull()

        /** Start a little ahead so the PLAY packet reaches every phone (even a few hops away) before the moment comes. */
        const val LEAD_MS = 1_500L

        /**
         * A player further than this from where it should be gets moved (seek). Below it the difference is not worth a
         * seek, which itself makes a small glitch.
         */
        const val CORRECT_ABOVE_MS = 40L

        /** Player position error, wrapped for a looping track (just before the end vs just after the start). */
        fun error(actualMs: Long, expectedMs: Long, durationMs: Long, loop: Boolean): Long {
            val d = actualMs - expectedMs
            if (!loop || durationMs <= 0) return d
            val w = ((d % durationMs) + durationMs) % durationMs
            return if (w > durationMs / 2) w - durationMs else w
        }
    }
}

/**
 * The clock half of synced speakers on one phone: answers clock questions (the coordinator) and asks them (everyone
 * else), over the multi-hop layer so a phone a few hops away is synced too. [clock] must be a steady clock
 * (Android: elapsedRealtime), not the wall clock, which can jump.
 */
class SpeakerClock(
    private val router: HopRouter,
    private val clock: () -> Long,
    private val env: String = "fake",
    private val log: (String) -> Unit = {},
) {
    val sync = ClockSync()

    /** Handles a clock packet; returns false for anything else. */
    suspend fun onPacket(h: HopHeader): Boolean {
        when (h.kind) {
            SpeakerKinds.TIME_Q -> router.send(SpeakerKinds.TIME_A, to = h.origin,
                meta = mapOf("t0" to (h.meta["t0"] ?: return true), "t1" to "${clock()}"))
            SpeakerKinds.TIME_A -> {
                val t0 = h.meta["t0"]?.toLongOrNull() ?: return true
                val t1 = h.meta["t1"]?.toLongOrNull() ?: return true
                sync.add(t0, t1, clock())?.let {
                    log("BENCH env=$env metric=clock_offset_ms value=${it.offsetMs} rtt_ms=${it.rttMs} best_rtt_ms=${sync.best?.rttMs} peer=${h.origin}")
                }
            }
            else -> return false
        }
        return true
    }

    suspend fun ask(coordinator: String) = router.send(SpeakerKinds.TIME_Q, to = coordinator, meta = mapOf("t0" to "${clock()}"))
}

/**
 * A metronome track (16-bit mono WAV): a short click on every beat, a higher one on the first beat of each bar.
 * Built in so a demo needs no music file, and because clicks make any timing difference between phones easy to hear.
 */
object Metronome {
    fun wav(bpm: Int = 120, seconds: Int = 30, sampleRate: Int = 22_050, beatsPerBar: Int = 4): ByteArray {
        val n = sampleRate * seconds
        val pcm = ShortArray(n)
        val beat = sampleRate * 60.0 / bpm
        val clickLen = (sampleRate * 0.03).roundToInt() // 30 ms
        var b = 0
        while (b * beat < n) {
            val start = (b * beat).roundToInt()
            val hz = if (b % beatsPerBar == 0) 1_760.0 else 1_100.0
            for (i in 0 until clickLen) {
                if (start + i >= n) break
                val env = exp(-i / (clickLen / 5.0))
                pcm[start + i] = (sin(2 * PI * hz * i / sampleRate) * env * 0.8 * Short.MAX_VALUE).roundToInt().toShort()
            }
            b++
        }
        return pcmToWav(pcm, sampleRate)
    }

    fun durationMs(wav: ByteArray): Long {
        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val rate = bb.getInt(24)
        val bytes = bb.getInt(40)
        return bytes * 1000L / (rate * 2)
    }

    /** Samples where a click is first heard (for tests; a click is a sine, so it starts one sample after its beat). */
    fun clickStarts(wav: ByteArray): List<Int> {
        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(40) / 2
        val out = mutableListOf<Int>()
        var quiet = 1_000
        for (i in 0 until count) {
            val loud = abs(bb.getShort(44 + i * 2).toInt()) > 1_000
            if (loud && quiet > 100) out += i
            quiet = if (loud) 0 else minOf(quiet + 1, 1_000)
        }
        return out
    }

    private fun pcmToWav(pcm: ShortArray, rate: Int): ByteArray {
        val data = pcm.size * 2
        val bb = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(data)
        pcm.forEach { bb.putShort(it) }
        return ByteArrayOutputStream().apply { write(bb.array()) }.toByteArray()
    }
}
