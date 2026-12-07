package dev.snh26.devicemesh.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.snh26.mesh.job.PhotoShrink
import dev.snh26.mesh.job.Transcribe
import dev.snh26.mesh.job.VideoShrink
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * The Android half of the media jobs (the task formats and planning are in mesh-core, MediaJobs.kt):
 * - photo shrink: one photo per task, on any phone;
 * - transcription: the coordinator decodes the recording to 16 kHz mono and cuts it; pieces go to phones with the model;
 * - video shrink: the coordinator cuts the video at keyframes (still compressed), each phone decodes and re-encodes its
 *   segments, the coordinator joins them with the original sound.
 * All blocking: call on Dispatchers.Default / IO, never on the mesh thread.
 */
object MediaWork {
    private fun now() = System.nanoTime() / 1_000_000

    // ---------------- Photo shrink (any phone) ----------------

    fun shrinkPhoto(task: ByteArray): ByteArray {
        val t0 = now()
        val (req, jpeg) = PhotoShrink.readTask(task)
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
            require(bounds.outWidth > 0) { "not a photo" }
            val opts = BitmapFactory.Options().apply { inSampleSize = PhotoShrink.sampleSize(bounds.outWidth, bounds.outHeight, req.maxSide) }
            var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: error("not a photo")
            val (w, h) = PhotoShrink.targetSize(bmp.width, bmp.height, req.maxSide)
            if (w != bmp.width || h != bmp.height) bmp = Bitmap.createScaledBitmap(bmp, w, h, true)
            // The camera stores "turn me" in the photo's metadata; the metadata is dropped, so turn the pixels instead.
            if (req.rotation != 0) {
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(req.rotation.toFloat()) }, true)
            }
            var faces = 0
            if (req.blurFaces) FaceBlur.blur(bmp).let { bmp = it.bitmap; faces = it.faces }
            // A fresh JPEG has no metadata at all: no location, no camera serial, no time.
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, req.quality, out)
            PhotoShrink.result(PhotoShrink.Result(bmp.width, bmp.height, jpeg.size, out.size(), faces, now() - t0), out.toByteArray())
        } catch (e: Throwable) {
            PhotoShrink.result(PhotoShrink.Result(inBytes = jpeg.size, ms = now() - t0, error = e.message ?: e.javaClass.simpleName))
        }
    }

    /** Degrees to turn a photo upright, from its EXIF orientation (coordinator, before the bytes leave). */
    fun photoRotation(path: String): Int = runCatching {
        when (android.media.ExifInterface(path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    // ---------------- Transcription: decoding the recording (coordinator) ----------------

    /** Any audio (or video) file Android can decode, as mono 16 kHz 16-bit samples. */
    fun decodeAudio(path: String): ShortArray {
        val ex = MediaExtractor().apply { setDataSource(path) }
        try {
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: error("no sound in this file")
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(format, null, null, 0)
            dec.start()
            var down: Transcribe.Downsampler? = null
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var buf = ShortArray(0)
            try {
                while (true) {
                    if (!inDone) {
                        val i = dec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                            if (n < 0) {
                                dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val o = dec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = dec.outputFormat
                        down = Transcribe.Downsampler(f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), f.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    } else if (o >= 0) {
                        if (info.size > 0) {
                            val d = down ?: Transcribe.Downsampler(
                                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                            ).also { down = it }
                            val sb = dec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                            val n = info.size / 2
                            if (buf.size < n) buf = ShortArray(n)
                            sb.position(info.offset / 2)
                            sb.get(buf, 0, n)
                            d.push(buf, n)
                        }
                        dec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                dec.stop()
                dec.release()
            }
            return down?.result() ?: ShortArray(0)
        } finally {
            ex.release()
        }
    }

    fun toBytes(samples: ShortArray, from: Int, to: Int): ByteArray {
        val b = ByteBuffer.allocate((to - from) * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in from until to) b.putShort(samples[i])
        return b.array()
    }

    // ---------------- Video shrink ----------------

    /** This phone can re-encode Full HD video (advertised as the vshrink ability). */
    val canEncodeVideo: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c ->
                c.isEncoder && VideoShrink.OUT_MIME in c.supportedTypes.map { it.lowercase() } &&
                    c.getCapabilitiesForType(VideoShrink.OUT_MIME).videoCapabilities.isSizeSupported(1920, 1080)
            }
        }.getOrDefault(false)
    }

    class AudioTrack(val format: MediaFormat, val samples: List<Triple<Long, Int, ByteArray>>)
    class Source(
        val width: Int, val height: Int, val rotation: Int, val durationUs: Long, val inBytes: Long,
        val tasks: List<ByteArray>, val audio: AudioTrack?,
    )

    /** Coordinator: the video's frames (still compressed), cut at keyframes into about [segments] tasks. */
    fun splitVideo(path: String, segments: Int, quality: Double): Source {
        // The whole video is held in memory while it is cut (about three copies at the peak), so cap the size.
        val mb = File(path).length() / (1024 * 1024)
        require(mb <= VideoShrink.MAX_MB) { "videos up to ${VideoShrink.MAX_MB} MB (this one is $mb MB)" }
        val ex = MediaExtractor().apply { setDataSource(path) }
        try {
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: error("no video in this file")
            val f = ex.getTrackFormat(track)
            val mime = f.getString(MediaFormat.KEY_MIME)!!
            val w = f.getInteger(MediaFormat.KEY_WIDTH)
            val h = f.getInteger(MediaFormat.KEY_HEIGHT)
            require(maxOf(w, h) <= 1920 && minOf(w, h) <= 1080) { "videos up to 1080p (this one is ${w}×$h)" }
            val rotation = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
            val fps = if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() } else 30
            val csd = (0..2).mapNotNull { i -> f.getByteBuffer("csd-$i")?.let { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } } }
            val duration = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
            ex.selectTrack(track)
            val data = ByteArrayOutputStream()
            val samples = mutableListOf<VideoShrink.Sample>()
            val keys = mutableListOf<Int>()
            val buf = ByteBuffer.allocate(8 * 1024 * 1024)
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val key = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                if (key) keys += samples.size
                if (keys.isNotEmpty()) { // anything before the first keyframe can't be decoded on its own
                    samples += VideoShrink.Sample(ex.sampleTime, if (key) 1 else 0, n)
                    data.write(buf.array(), 0, n)
                }
                ex.advance()
            }
            require(samples.isNotEmpty()) { "no frames" }
            val all = data.toByteArray()
            val offsets = LongArray(samples.size + 1).also { o -> samples.forEachIndexed { i, s -> o[i + 1] = o[i] + s.size } }
            val ranges = VideoShrink.plan(keys.map { it - keys.first() }, samples.size, segments)
            // Never aim above 60 % of the source's own video bitrate: an already small video would otherwise come out bigger.
            val sourceBitrate = if (duration > 0) (all.size * 8L * 1_000_000 / duration).toInt() else Int.MAX_VALUE
            val bitrate = minOf(VideoShrink.bitrate(w, h, fps, quality), (sourceBitrate * 0.6).toInt()).coerceAtLeast(200_000)
            val tasks = ranges.mapIndexed { i, r ->
                val seg = VideoShrink.Segment(i, mime, w, h, csd.map(VideoShrink::b64), bitrate, fps, samples.subList(r.first, r.last + 1))
                VideoShrink.task(seg, all.copyOfRange(offsets[r.first].toInt(), offsets[r.last + 1].toInt()))
            }
            return Source(w, h, rotation, duration, File(path).length(), tasks, readAudio(path))
        } finally {
            ex.release()
        }
    }

    /** The original sound, copied as is (not re-encoded). */
    private fun readAudio(path: String): AudioTrack? {
        val ex = MediaExtractor().apply { setDataSource(path) }
        try {
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: return null
            ex.selectTrack(track)
            val out = mutableListOf<Triple<Long, Int, ByteArray>>()
            val buf = ByteBuffer.allocate(1024 * 1024)
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                out += Triple(ex.sampleTime, ex.sampleFlags, buf.array().copyOf(n))
                ex.advance()
            }
            return AudioTrack(ex.getTrackFormat(track), out)
        } finally {
            ex.release()
        }
    }

    /**
     * Any phone: decode one segment straight into the encoder's input surface (no copy through memory, no pixel
     * conversion) and keep what the encoder produces.
     */
    fun transcode(task: ByteArray): ByteArray {
        val t0 = now()
        val (seg, body) = VideoShrink.readTask(task)
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        try {
            val encFormat = MediaFormat.createVideoFormat(VideoShrink.OUT_MIME, seg.width, seg.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, seg.bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, seg.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val enc = MediaCodec.createEncoderByType(VideoShrink.OUT_MIME).also { encoder = it }
            enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = enc.createInputSurface()
            enc.start()
            val decFormat = MediaFormat.createVideoFormat(seg.mime, seg.width, seg.height).apply {
                seg.csd.forEachIndexed { i, c -> setByteBuffer("csd-$i", ByteBuffer.wrap(VideoShrink.unb64(c))) }
            }
            val dec = MediaCodec.createDecoderByType(seg.mime).also { decoder = it }
            dec.configure(decFormat, surface, null, 0)
            dec.start()

            val out = ByteArrayOutputStream()
            val outSamples = mutableListOf<VideoShrink.Sample>()
            var csd = emptyList<String>()
            val info = MediaCodec.BufferInfo()
            var fed = 0
            var offset = 0
            var inDone = false
            var decDone = false
            var encDone = false
            val deadline = now() + 10 * 60_000
            while (!encDone) {
                check(now() < deadline) { "segment took over 10 minutes" }
                if (!inDone) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        if (fed == seg.samples.size) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            val s = seg.samples[fed++]
                            dec.getInputBuffer(i)!!.apply { clear(); put(body, offset, s.size) }
                            offset += s.size
                            dec.queueInputBuffer(i, 0, s.size, s.ptsUs, if (s.flags == 1) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        }
                    }
                }
                if (!decDone) {
                    val o = dec.dequeueOutputBuffer(info, 5_000)
                    if (o >= 0) {
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        // Hands the frame to the encoder's surface, stamped with its original time.
                        if (info.size > 0) dec.releaseOutputBuffer(o, info.presentationTimeUs * 1000) else dec.releaseOutputBuffer(o, false)
                        if (eos) {
                            enc.signalEndOfInputStream()
                            decDone = true
                        }
                    }
                }
                val e = enc.dequeueOutputBuffer(info, 5_000)
                if (e == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = enc.outputFormat
                    csd = (0..1).mapNotNull { i -> f.getByteBuffer("csd-$i")?.let { b -> VideoShrink.b64(ByteArray(b.remaining()).also { b.duplicate().get(it) }) } }
                } else if (e >= 0) {
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0) {
                        val b = enc.getOutputBuffer(e)!!
                        val bytes = ByteArray(info.size)
                        b.position(info.offset)
                        b.get(bytes)
                        out.write(bytes)
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        outSamples += VideoShrink.Sample(info.presentationTimeUs, if (key) 1 else 0, info.size)
                    }
                    enc.releaseOutputBuffer(e, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encDone = true
                }
            }
            MeshEngine.log("MESH vshrink_segment index=${seg.index} frames_in=${seg.samples.size} frames_out=${outSamples.size} ms=${now() - t0}")
            return VideoShrink.result(VideoShrink.Encoded(seg.index, csd, outSamples, now() - t0), out.toByteArray())
        } catch (e: Throwable) {
            return VideoShrink.result(VideoShrink.Encoded(seg.index, ms = now() - t0, error = e.message ?: e.javaClass.simpleName))
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
        }
    }

    /**
     * Coordinator: the re-encoded segments in order, plus the original sound, into one MP4. Phones' encoders may set
     * themselves up slightly differently, so a segment whose setup data differs from the first carries its own in front
     * of its first frame (H.264 allows that mid-stream).
     */
    fun join(src: Source, results: List<ByteArray>, out: File): File {
        val parts = results.map { VideoShrink.readResult(it) }.sortedBy { it.first.index }
        parts.firstOrNull { it.first.error != null }?.let { error("a segment failed: ${it.first.error}") }
        val first = parts.first().first
        require(first.csd.isNotEmpty()) { "the encoder gave no setup data" }
        val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val vf = MediaFormat.createVideoFormat(VideoShrink.OUT_MIME, src.width, src.height).apply {
                first.csd.forEachIndexed { i, c -> setByteBuffer("csd-$i", ByteBuffer.wrap(VideoShrink.unb64(c))) }
            }
            val v = mux.addTrack(vf)
            val a = src.audio?.let { mux.addTrack(it.format) }
            mux.setOrientationHint(src.rotation)
            mux.start()
            val info = MediaCodec.BufferInfo()
            var lastPts = -1L
            for ((enc, body) in parts) {
                var off = 0
                val ownSetup = if (enc.csd != first.csd) enc.csd.map(VideoShrink::unb64).fold(ByteArray(0)) { x, y -> x + y } else ByteArray(0)
                enc.samples.forEachIndexed { i, s ->
                    var data = body.copyOfRange(off, off + s.size)
                    off += s.size
                    if (i == 0 && ownSetup.isNotEmpty()) data = ownSetup + data
                    if (s.ptsUs <= lastPts) return@forEachIndexed // a frame two phones both made at a boundary
                    lastPts = s.ptsUs
                    info.set(0, data.size, s.ptsUs, if (s.flags == 1) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(v, ByteBuffer.wrap(data), info)
                }
            }
            if (a != null) for ((pts, flags, data) in src.audio!!.samples) {
                info.set(0, data.size, pts, if (flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                mux.writeSampleData(a, ByteBuffer.wrap(data), info)
            }
            mux.stop()
        } finally {
            runCatching { mux.release() }
        }
        return out
    }
}

/**
 * Records from the microphone to an AAC file (.m4a): push-to-talk voice messages and long recordings to transcribe.
 * One recording at a time. The app shows its "microphone in use" bar while it runs.
 */
object VoiceRecorder {
    private var rec: android.media.MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L

    val recording get() = rec != null

    /** Returns null when recording started, otherwise the reason. */
    fun start(ctx: android.content.Context, name: String): String? {
        if (rec != null) return "already recording"
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return "microphone permission not granted"
        val f = File(File(ctx.cacheDir, "voice").apply { mkdirs() }, "$name.m4a")
        return try {
            val r = if (android.os.Build.VERSION.SDK_INT >= 31) android.media.MediaRecorder(ctx) else @Suppress("DEPRECATION") android.media.MediaRecorder()
            r.setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16_000) // speech: small files, and the speech model wants 16 kHz anyway
            r.setAudioEncodingBitRate(32_000)
            r.setAudioChannels(1)
            r.setOutputFile(f.path)
            r.prepare()
            r.start()
            rec = r
            file = f
            startedAt = System.currentTimeMillis()
            null
        } catch (e: Exception) {
            rec = null
            e.message ?: e.javaClass.simpleName
        }
    }

    /** Stops and returns the file and its length in ms; null if nothing usable was recorded (too short). */
    fun stop(): Pair<File, Long>? {
        val r = rec ?: return null
        rec = null
        val ms = System.currentTimeMillis() - startedAt
        val ok = runCatching { r.stop() }.isSuccess // fails if stopped right after starting (no audio yet)
        r.release()
        return file?.takeIf { ok && ms >= 400 }?.let { it to ms }
    }
}
