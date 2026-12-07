package dev.snh26.mesh.job

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A task or result that is a small JSON header plus raw bytes (a photo, audio samples, video frames):
 * [u32 header length][header JSON][body]. The body is never base64'd, so big media costs nothing extra on the radio.
 */
object Framed {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun <T> pack(serializer: KSerializer<T>, header: T, body: ByteArray = ByteArray(0)): ByteArray {
        val h = json.encodeToString(serializer, header).encodeToByteArray()
        return ByteBuffer.allocate(4 + h.size + body.size).putInt(h.size).put(h).put(body).array()
    }

    fun <T> unpack(serializer: KSerializer<T>, bytes: ByteArray): Pair<T, ByteArray> {
        val b = ByteBuffer.wrap(bytes)
        val n = b.int
        require(n in 0..(bytes.size - 4)) { "bad frame" }
        val header = json.decodeFromString(serializer, String(bytes, 4, n, Charsets.UTF_8))
        return header to bytes.copyOfRange(4 + n, bytes.size)
    }
}

/**
 * Batch photo shrink: many photos made small enough to send (long side, JPEG quality), with the location and other
 * metadata dropped and, optionally, faces blurred. One photo per task.
 */
object PhotoShrink {
    const val KIND = "shrink"

    @Serializable
    data class Request(val maxSide: Int, val quality: Int, val rotation: Int = 0, val blurFaces: Boolean = false)

    @Serializable
    data class Result(
        val width: Int = 0, val height: Int = 0, val inBytes: Int = 0, val outBytes: Int = 0,
        val faces: Int = 0, val ms: Long = 0, val error: String? = null,
    )

    fun task(req: Request, jpeg: ByteArray) = Framed.pack(Request.serializer(), req, jpeg)
    fun readTask(b: ByteArray) = Framed.unpack(Request.serializer(), b)
    fun result(r: Result, jpeg: ByteArray = ByteArray(0)) = Framed.pack(Result.serializer(), r, jpeg)
    fun readResult(b: ByteArray) = Framed.unpack(Result.serializer(), b)

    fun job(id: String, req: Request, photos: List<ByteArray>, rotations: List<Int>) =
        MeshJob(id, KIND, photos.mapIndexed { i, p -> task(req.copy(rotation = rotations.getOrElse(i) { 0 }), p) })

    /** Output size: the long side becomes [maxSide], aspect kept, never enlarged. */
    fun targetSize(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        val long = max(w, h)
        if (long <= maxSide) return w to h
        val k = maxSide.toDouble() / long
        return max(1, (w * k).roundToInt()) to max(1, (h * k).roundToInt())
    }

    /**
     * JPEG decoders can skip pixels while decoding (powers of two), which is much faster and uses less memory than
     * decoding everything and scaling down. The largest step that still leaves at least [maxSide] on the long side.
     */
    fun sampleSize(w: Int, h: Int, maxSide: Int): Int {
        var s = 1
        while (max(w, h) / (s * 2) >= maxSide) s *= 2
        return s
    }
}

/**
 * Long-recording transcription: a long recording is cut into pieces of about [TARGET_MS] at quiet moments (so no
 * word is cut in half), each phone turns its pieces into text with the offline speech model, and the pieces are
 * joined in order with their start times.
 */
object Transcribe {
    const val RATE = 16_000
    const val TARGET_MS = 30_000L
    fun kind(lang: String) = "transcribe.$lang"

    @Serializable
    data class Request(val lang: String, val startMs: Long)

    @Serializable
    data class Piece(val startMs: Long, val endMs: Long = 0, val text: String = "", val ms: Long = 0, val error: String? = null)

    private val json = Json { ignoreUnknownKeys = true }

    fun task(req: Request, pcm16: ByteArray) = Framed.pack(Request.serializer(), req, pcm16)
    fun readTask(b: ByteArray) = Framed.unpack(Request.serializer(), b)
    fun encode(p: Piece) = json.encodeToString(Piece.serializer(), p).encodeToByteArray()
    fun decode(b: ByteArray) = json.decodeFromString(Piece.serializer(), b.decodeToString())

    /**
     * Where to cut [samples] (mono, [rate] Hz): sample indices from 0 to samples.size. Each cut is the quietest
     * [windowMs] stretch within ±[searchMs] of every [targetMs], measured by average loudness.
     */
    fun cuts(samples: ShortArray, rate: Int = RATE, targetMs: Long = TARGET_MS, searchMs: Long = 4_000, windowMs: Long = 100): List<Int> {
        val n = samples.size
        val target = (targetMs * rate / 1000).toInt()
        val search = (searchMs * rate / 1000).toInt()
        val window = max(1, (windowMs * rate / 1000).toInt())
        val out = mutableListOf(0)
        var at = 0
        while (n - at > target + search) {
            val from = at + target - search
            val to = min(n - window, at + target + search)
            var best = from
            var bestLoud = Long.MAX_VALUE
            var i = from
            while (i <= to) {
                var sum = 0L
                for (j in i until i + window) sum += abs(samples[j].toInt())
                if (sum < bestLoud) { bestLoud = sum; best = i }
                i += window / 2
            }
            at = best + window / 2
            out += at
        }
        out += n
        return out
    }

    /**
     * Turns decoded audio (interleaved 16-bit, any channel count and rate) into mono [RATE] Hz as it streams in, so a
     * long recording never has to sit in memory at its original rate. Each output sample is the average of the input
     * frames that fall in its 1/16000 s slot (a simple low-pass, so speech isn't distorted by the rate change).
     */
    class Downsampler(private val channels: Int, private val rate: Int, maxSeconds: Int = 1_800) {
        private val out = ShortArray(maxSeconds * RATE)
        var size = 0
            private set
        private var frame = 0L
        private var sum = 0L
        private var count = 0

        fun push(pcm: ShortArray, n: Int = pcm.size) {
            var i = 0
            while (i + channels <= n) {
                var s = 0
                for (c in 0 until channels) s += pcm[i + c]
                sum += s / channels
                count++
                frame++
                i += channels
                // The output slot ends once the input passes (size + 1) / RATE seconds.
                if (frame * RATE >= (size + 1).toLong() * rate) {
                    check(size < out.size) { "recordings up to ${out.size / RATE / 60} minutes" }
                    out[size++] = (sum / count).toInt().toShort()
                    sum = 0
                    count = 0
                }
            }
        }

        fun result(): ShortArray = out.copyOf(size)
    }

    fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
    }

    /** "[00:30] text" lines, in order; empty pieces left out. */
    fun transcript(pieces: List<Piece>): String =
        pieces.sortedBy { it.startMs }.filter { it.text.isNotBlank() }.joinToString("\n\n") { "[${clock(it.startMs)}] ${it.text.trim()}" }
}

/**
 * Video shrink: a phone video is cut at its keyframes (where a decoder can start without earlier frames) into
 * segments; each phone decodes its segments and encodes them again at a lower bitrate; the coordinator puts the
 * segments back in order with the original sound. A segment travels as the already-compressed frames, not pixels.
 */
object VideoShrink {
    const val KIND = "vshrink"
    const val OUT_MIME = "video/avc"

    /** Largest video accepted: the coordinator holds it in memory while cutting it (about 45 s of phone Full HD). */
    const val MAX_MB = 100

    @Serializable
    data class Sample(val ptsUs: Long, val flags: Int, val size: Int)

    /** One segment to re-encode: source format, its codec setup data, and its compressed frames (body). */
    @Serializable
    data class Segment(
        val index: Int, val mime: String, val width: Int, val height: Int,
        val csd: List<String>, val bitrate: Int, val fps: Int, val samples: List<Sample>,
    )

    /** A re-encoded segment: the encoder's setup data and its frames (body). */
    @Serializable
    data class Encoded(val index: Int, val csd: List<String> = emptyList(), val samples: List<Sample> = emptyList(), val ms: Long = 0, val error: String? = null)

    fun task(seg: Segment, body: ByteArray) = Framed.pack(Segment.serializer(), seg, body)
    fun readTask(b: ByteArray) = Framed.unpack(Segment.serializer(), b)
    fun result(e: Encoded, body: ByteArray = ByteArray(0)) = Framed.pack(Encoded.serializer(), e, body)
    fun readResult(b: ByteArray) = Framed.unpack(Encoded.serializer(), b)

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)

    /**
     * Groups the frames into about [segments] runs of whole GOPs (a GOP = a keyframe and the frames after it, up to the
     * next keyframe). [keyframes] = indices of keyframes in decode order; the first frame must be one.
     */
    fun plan(keyframes: List<Int>, frameCount: Int, segments: Int): List<IntRange> {
        require(keyframes.isNotEmpty() && keyframes.first() == 0) { "the video must start with a keyframe" }
        val gops = keyframes.mapIndexed { i, k -> k until (keyframes.getOrNull(i + 1) ?: frameCount) }
        val want = segments.coerceIn(1, gops.size)
        val out = mutableListOf<IntRange>()
        var g = 0
        for (s in 0 until want) {
            val take = (gops.size - g) / (want - s) // spread the remainder over the last segments
            val first = gops[g]
            val last = gops[g + take - 1]
            out += first.first..last.last
            g += take
        }
        return out
    }

    /** Bitrate for the chosen size: about 0.1 bits per pixel per frame (good on a phone screen), at least 300 kbit/s. */
    fun bitrate(width: Int, height: Int, fps: Int, bitsPerPixel: Double = 0.1): Int =
        max(300_000, (width.toLong() * height * fps * bitsPerPixel).toInt())
}
