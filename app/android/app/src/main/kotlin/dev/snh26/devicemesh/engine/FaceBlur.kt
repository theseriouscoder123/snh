package dev.snh26.devicemesh.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.Rect
import android.media.FaceDetector
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions

/**
 * Feature #4, privacy: finds faces and pixelates them on the phone that took the photos, so a photo's faces never
 * leave it. Runs on the SENDING phone before the photo goes on the radio. If detection fails the caller must not send
 * the photo (fail closed), never send it unblurred.
 *
 * Two detectors (D-020):
 * - ML Kit face detection via Google Play services (better: profiles, small faces). Its model is a Play services
 *   download, which can be missing (no account, never online, still downloading).
 * - Android's built-in android.media.FaceDetector as the fallback: part of the OS, offline, no download, but it only
 *   finds roughly frontal faces.
 */
object FaceBlur {
    data class Result(val bitmap: Bitmap, val faces: Int, val detector: String)

    // Accurate mode + small minimum face size: in a crowd or a wide shot faces are small, and a missed face is the
    // costly mistake here (a false positive only blurs a patch of wall).
    private val mlKit by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setMinFaceSize(0.05f)
                .build(),
        )
    }

    /** Returns a copy of [src] with every face pixelated. Blocking: call off the main thread. */
    fun blur(src: Bitmap): Result {
        val (boxes, detector) = try {
            Tasks.await(mlKit.process(InputImage.fromBitmap(src, 0))).map { it.boundingBox } to "mlkit"
        } catch (e: Exception) {
            val unavailable = generateSequence<Throwable>(e) { it.cause }
                .any { it is MlKitException && it.errorCode == MlKitException.UNAVAILABLE }
            if (!unavailable) throw e // a real failure: the caller sends nothing
            builtIn(src) to "android"
        }
        if (boxes.isEmpty()) return Result(src, 0, detector)
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        for (b in boxes) {
            // Grow the box by 25%: the detector's box is tight around the features; hair, ears and jaw also identify.
            val padX = b.width() / 4
            val padY = b.height() / 4
            val r = Rect(
                (b.left - padX).coerceAtLeast(0), (b.top - padY).coerceAtLeast(0),
                (b.right + padX).coerceAtMost(out.width), (b.bottom + padY).coerceAtMost(out.height),
            )
            if (r.width() < 2 || r.height() < 2) continue
            // Pixelate: shrink the face to ~6 blocks across, then scale back up without smoothing. Blocks that coarse
            // carry too little detail to recognise someone, unlike a light blur.
            val face = Bitmap.createBitmap(out, r.left, r.top, r.width(), r.height())
            val blocks = 6
            val small = Bitmap.createScaledBitmap(face, blocks, (blocks * r.height() / r.width()).coerceAtLeast(1), true)
            val big = Bitmap.createScaledBitmap(small, r.width(), r.height(), false)
            canvas.drawBitmap(big, r.left.toFloat(), r.top.toFloat(), null)
        }
        return Result(out, boxes.size, detector)
    }

    /**
     * Android's built-in detector. It needs an RGB_565 bitmap with an even width, and reports each face as the point
     * between the eyes plus the eye distance; a face is roughly 2.4 × that wide and 3 × that tall, centred a little
     * below the eyes.
     */
    private fun builtIn(src: Bitmap): List<Rect> {
        val w = src.width and 1.inv()
        val bmp = Bitmap.createBitmap(src, 0, 0, w, src.height).copy(Bitmap.Config.RGB_565, false)
        val found = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
        val n = FaceDetector(w, bmp.height, MAX_FACES).findFaces(bmp, found)
        val mid = PointF()
        return (0 until n).mapNotNull { found[it] }.map { f ->
            f.getMidPoint(mid)
            val e = f.eyesDistance()
            Rect((mid.x - 1.2f * e).toInt(), (mid.y - 1.2f * e).toInt(), (mid.x + 1.2f * e).toInt(), (mid.y + 1.8f * e).toInt())
        }
    }

    private const val MAX_FACES = 16
}
