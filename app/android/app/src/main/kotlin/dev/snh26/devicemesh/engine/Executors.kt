package dev.snh26.devicemesh.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.snh26.mesh.job.Gateway
import dev.snh26.mesh.job.HashTileExecutor
import dev.snh26.mesh.job.Interpreter
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.Ocr
import dev.snh26.mesh.job.PhotoAnalysis
import dev.snh26.mesh.job.PhotoLabel
import dev.snh26.mesh.job.PhotoResult
import dev.snh26.mesh.job.PhotoShrink
import dev.snh26.mesh.job.Transcribe
import dev.snh26.mesh.job.VideoShrink
import dev.snh26.mesh.job.Sensing
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The real task executors on this phone, by kind. CPU work runs on Dispatchers.Default and network on Dispatchers.IO,
 * never on the mesh thread (heartbeats must keep flowing while a task runs).
 */
class Executors(private val ctx: Context, rounds: Int) {
    private val hash = HashTileExecutor(rounds)
    // Created lazily and guarded: if ML Kit can't start on this phone, it just doesn't advertise LABEL
    // (capability negotiation) instead of breaking the whole session.
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS) }
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val mlKitReady: Boolean by lazy {
        try {
            labeler
            recognizer
            true
        } catch (e: Throwable) {
            android.util.Log.w("MESH", "MESH mlkit_unavailable error=${e.message}")
            false
        }
    }

    /** Interpreter abilities (feature #2): mic, offline speech-to-text, translation, text-to-speech. */
    val speech = Speech(ctx, MeshEngine::log).also { it.init() }
    private val clock = { System.nanoTime() / 1_000_000 }

    /** Sensing mesh (feature #6): sensors + camera. Tells this phone's user whenever the mesh uses its mic/camera. */
    val sensors = Sensors(ctx, MeshEngine::log, MeshEngine::privacyNote)

    val byKind: Map<String, TaskExecutor> = buildMap {
        put(TaskKinds.HASH, TaskExecutor { withContext(Dispatchers.Default) { hash.execute(it) } })
        put(TaskKinds.MANDELBROT, TaskExecutor { withContext(Dispatchers.Default) { Mandelbrot.executor.execute(it) } })
        put(TaskKinds.FETCH, Gateway.executor(::httpGet))
        put(TaskKinds.LABEL, TaskExecutor { analyzePhoto(it) })
        put(Ocr.KIND, TaskExecutor { readText(it) })
        put(Interpreter.LISTEN, Interpreter.listenExecutor(speech::record, clock))
        val stt = Interpreter.sttExecutor(speech::recognize, clock)
        val tr = Interpreter.translateExecutor(speech::translate, clock)
        val say = Interpreter.speakExecutor(speech::speak, clock)
        for (lang in listOf("hi", "en")) {
            put(Interpreter.stt(lang), stt)
            put(Interpreter.speak(lang), say)
        }
        put(Interpreter.translate("hi", "en"), tr)
        put(Interpreter.translate("en", "hi"), tr)
        // Media jobs (see MediaWork): heavy CPU / codec work, off the mesh thread.
        put(PhotoShrink.KIND, TaskExecutor { withContext(Dispatchers.Default) { MediaWork.shrinkPhoto(it) } })
        put(VideoShrink.KIND, TaskExecutor { withContext(Dispatchers.Default) { MediaWork.transcode(it) } })
        for (lang in listOf("hi", "en")) put(Transcribe.kind(lang), TaskExecutor { transcribe(it) })
        put(Sensing.SENSE, Sensing.senseExecutor(sensors::read, clock))
        put(Sensing.CAMERA, Sensing.cameraExecutor(sensors::capture))
    }

    /** Kinds this phone can run right now. FETCH only while it has validated internet (re-checked every heartbeat). */
    fun kinds(): List<String> = buildList {
        add(TaskKinds.HASH)
        add(TaskKinds.MANDELBROT)
        if (mlKitReady) {
            add(TaskKinds.LABEL)
            add(Ocr.KIND)
        }
        if (hasInternet(ctx)) add(TaskKinds.FETCH)
        add(PhotoShrink.KIND)
        if (MediaWork.canEncodeVideo) add(VideoShrink.KIND)
        speech.sttLanguages().forEach { add(Transcribe.kind(it)) }
        addAll(speech.kinds())
        addAll(sensors.kinds())
    }

    private suspend fun httpGet(url: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.instanceFollowRedirects = false // a redirect could lead off the allow-list
            val status = conn.responseCode
            val stream = if (status in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { r ->
                val buf = CharArray(Gateway.MAX_BODY_CHARS)
                val n = r.read(buf)
                if (n > 0) String(buf, 0, n) else ""
            } ?: ""
            status to body
        } finally {
            conn.disconnect()
        }
    }

    /** ML Kit image labelling + text recognition, both on-device with bundled models. */
    private suspend fun analyzePhoto(jpeg: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        val t0 = System.nanoTime()
        val result = try {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: error("not an image")
            val image = InputImage.fromBitmap(bmp, 0)
            val labels = labeler.process(image).await()
                .filter { it.confidence >= 0.5f }
                .map { PhotoLabel(it.text, it.confidence) }
            val text = recognizer.process(image).await().text
            PhotoResult(labels, text.take(2_000), (System.nanoTime() - t0) / 1_000_000)
        } catch (e: Exception) {
            PhotoResult(emptyList(), "", (System.nanoTime() - t0) / 1_000_000, error = e.message ?: e.javaClass.simpleName)
        }
        PhotoAnalysis.encode(result)
    }

    /** Long-recording transcription: one piece of the recording to text with the offline speech model. */
    private suspend fun transcribe(task: ByteArray): ByteArray {
        val t0 = System.nanoTime()
        val (req, pcm) = Transcribe.readTask(task)
        val endMs = req.startMs + pcm.size / 2 * 1000L / Transcribe.RATE
        return try {
            val text = speech.transcribe(pcm, req.lang)
            Transcribe.encode(Transcribe.Piece(req.startMs, endMs, text, (System.nanoTime() - t0) / 1_000_000))
        } catch (e: Exception) {
            Transcribe.encode(Transcribe.Piece(req.startMs, endMs, ms = (System.nanoTime() - t0) / 1_000_000, error = e.message ?: e.javaClass.simpleName))
        }
    }

    /** Document scanner step two: every line of text on a scanned page, with its box (for the searchable PDF). */
    private suspend fun readText(png: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        val t0 = System.nanoTime()
        val ms = { (System.nanoTime() - t0) / 1_000_000 }
        val page = try {
            val bmp = BitmapFactory.decodeByteArray(png, 0, png.size) ?: error("not an image")
            val text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
            val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { l ->
                l.boundingBox?.let { b -> Ocr.Line(l.text, b.left, b.top, b.right, b.bottom) }
            }
            Ocr.PageText(bmp.width, bmp.height, lines, ms())
        } catch (e: Exception) {
            Ocr.PageText(0, 0, emptyList(), ms(), error = e.message ?: e.javaClass.simpleName)
        }
        Ocr.encode(page)
    }

    /** A photo ready for the radio: JPEG bytes, faces blurred in it, which detector looked ("mlkit", "android", "off"). */
    class Prepared(val jpeg: ByteArray, val faces: Int, val detector: String)

    companion object {
        fun hasInternet(ctx: Context): Boolean {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        /**
         * Prepares a photo for the mesh: downscale so the longest side is ≤ [maxSide] and re-encode as JPEG. Keeps radio
         * transfers small (~100–200 KB instead of several MB) without hurting ML Kit labels. With [blurFaces], faces are
         * pixelated first (feature #4) and the count is returned; the photo is only ever sent in that blurred form.
         */
        fun prepareJpeg(path: String, maxSide: Int = 1280, blurFaces: Boolean = false): Prepared {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: error("cannot decode ${File(path).name}")
            val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
            val blurred = if (blurFaces) FaceBlur.blur(scaled) else FaceBlur.Result(scaled, 0, "off")
            val jpeg = ByteArrayOutputStream().use { out ->
                blurred.bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                out.toByteArray()
            }
            return Prepared(jpeg, blurred.faces, blurred.detector)
        }
    }
}
