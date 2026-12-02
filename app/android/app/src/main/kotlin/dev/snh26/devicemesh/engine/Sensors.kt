package dev.snh26.devicemesh.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.ProcessLifecycleOwner
import dev.snh26.mesh.job.Sensing
import dev.snh26.mesh.job.Sensing.CaptureInfo
import dev.snh26.mesh.job.Sensing.CaptureRequest
import dev.snh26.mesh.job.Sensing.SenseReading
import dev.snh26.mesh.job.Sensing.SenseRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Feature #6 on Android: this phone's sensors and camera, offered to the mesh.
 * [onUse] tells the person holding this phone whenever the mesh used its mic or camera (privacy: no silent use).
 */
class Sensors(private val ctx: Context, private val log: (String) -> Unit, private val onUse: (String) -> Unit) {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    // In simulator mode the simulated phones share this phone's one mic and one camera: take turns.
    private val micLock = Mutex()
    private val cameraLock = Mutex()
    private val clock = { System.nanoTime() / 1_000_000 }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    private fun hasCamera() = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) && granted(Manifest.permission.CAMERA)

    /** "sense" always (battery at least); "camera" only with a camera and permission. */
    fun kinds(): List<String> = buildList {
        add(Sensing.SENSE)
        if (hasCamera()) add(Sensing.CAMERA)
    }

    // ---------------- Room snapshot ----------------

    suspend fun read(req: SenseRequest): SenseReading = coroutineScope {
        val light = async { sample(Sensor.TYPE_LIGHT, req.durationMs) { it.values[0].toDouble() }?.average() }
        val motion = async {
            // Shaking = how much the acceleration's size varies. Gravity is constant, so a phone lying still gives ~0.
            sample(Sensor.TYPE_ACCELEROMETER, req.durationMs) { e ->
                sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
            }?.let { xs -> if (xs.size < 2) null else xs.average().let { m -> sqrt(xs.sumOf { (it - m) * (it - m) } / xs.size) } }
        }
        val noise = async { if (granted(Manifest.permission.RECORD_AUDIO)) micLevel(req.durationMs) else null }
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        SenseReading(
            noiseDbfs = noise.await(),
            lux = light.await(),
            motion = motion.await(),
            batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = bm.isCharging,
        )
    }

    /** Values of one sensor over [ms]; null if this phone has no such sensor. */
    private suspend fun sample(type: Int, ms: Long, value: (SensorEvent) -> Double): List<Double>? {
        val sensor = sm.getDefaultSensor(type) ?: return null
        val xs = mutableListOf<Double>()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { synchronized(xs) { xs += value(e) } }
            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        try {
            delay(ms)
        } finally {
            sm.unregisterListener(listener)
        }
        // A light sensor only reports changes; no event at all in the window means we can't tell.
        return synchronized(xs) { xs.toList() }.ifEmpty { null }
    }

    /** Average microphone level over [ms] in dBFS (0 = full scale). Only the level is kept; no audio leaves the phone. */
    @SuppressLint("MissingPermission") // checked by the caller
    private suspend fun micLevel(ms: Long): Double = micLock.withLock {
        withContext(Dispatchers.IO) {
            val rate = 16_000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone busy" }
            onUse("microphone (noise level only)")
            val buf = ShortArray(rate / 10)
            var sumSq = 0.0
            var n = 0L
            try {
                rec.startRecording()
                val end = clock() + ms
                while (clock() < end) {
                    val r = rec.read(buf, 0, buf.size)
                    for (i in 0 until maxOf(r, 0)) { sumSq += buf[i].toDouble() * buf[i]; n++ }
                }
            } finally {
                rec.stop()
                rec.release()
            }
            val rms = if (n == 0L) 0.0 else sqrt(sumSq / n)
            if (rms < 1.0) -90.0 else 20 * log10(rms / 32768.0)
        }
    }

    // ---------------- Camera ----------------

    /**
     * Opens the camera, waits until [CaptureRequest.delayMs] after the command arrived, takes one photo, closes the
     * camera. If opening took longer than the delay, the photo is late by the difference ([CaptureInfo.lateMs]).
     */
    suspend fun capture(req: CaptureRequest): Pair<CaptureInfo, ByteArray> {
        val arrived = clock()
        return cameraLock.withLock {
            val provider = cameraProvider()
            val shot = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
            val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA
            else CameraSelector.DEFAULT_FRONT_CAMERA
            withContext(Dispatchers.Main) { provider.bindToLifecycle(ProcessLifecycleOwner.get(), selector, shot) }
            try {
                onUse("camera (one photo)")
                val openMs = clock() - arrived
                val wait = req.delayMs - (clock() - arrived)
                if (wait > 0) delay(wait)
                val lateMs = maxOf(0, -wait)
                // Android only lets an app use the camera while it is open on screen.
                val image = withTimeout(10_000) { takePicture(shot) }
                val (jpeg, w, h) = image.use { toJpeg(it, req.maxSide, req.jpegQuality) }
                CaptureInfo(w, h, openMs = openMs, lateMs = lateMs) to jpeg
            } finally {
                withContext(Dispatchers.Main) { provider.unbind(shot) } // camera off again (and its privacy dot)
            }
        }
    }

    private suspend fun cameraProvider(): ProcessCameraProvider = suspendCancellableCoroutine { cont ->
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({
            try { cont.resume(f.get()) } catch (e: Exception) { cont.resumeWithException(e) }
        }, ContextCompat.getMainExecutor(ctx))
    }

    private suspend fun takePicture(shot: ImageCapture): ImageProxy = suspendCancellableCoroutine { cont ->
        shot.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) = cont.resume(image)
            override fun onError(e: ImageCaptureException) = cont.resumeWithException(e)
        })
    }

    /** Camera JPEG → upright, longest side ≤ [maxSide], re-encoded (small enough to cross the mesh quickly). */
    private fun toJpeg(image: ImageProxy, maxSide: Int, quality: Int): Triple<ByteArray, Int, Int> {
        val buf = image.planes[0].buffer
        val raw = ByteArray(buf.remaining()).also { buf.get(it) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("cannot decode camera image")
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val m = Matrix().apply { postScale(scale, scale); postRotate(image.imageInfo.rotationDegrees.toFloat()) }
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val jpeg = ByteArrayOutputStream().use { s -> out.compress(Bitmap.CompressFormat.JPEG, quality, s); s.toByteArray() }
        return Triple(jpeg, out.width, out.height)
    }
}
