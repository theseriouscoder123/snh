package dev.snh26.devicemesh.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.provider.MediaStore
import java.io.File

/**
 * Feature #5's "Document scanner" plugin, the Android side: photo -> upright grey pixels for the mesh, and the finished
 * black-and-white page -> PNG. The scanning itself happens in the plugin on the phones that installed it.
 */
object PageImage {
    class Gray(val pixels: ByteArray, val width: Int, val height: Int)

    /**
     * Decodes the photo, turns it upright (camera photos are often stored sideways with an EXIF rotation tag), scales it
     * so the width is at most [maxWidth] (enough for handwriting, small enough to send quickly) and converts to grey.
     */
    fun loadGray(path: String, maxWidth: Int = 1200): Gray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxWidth) sample *= 2
        var bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("cannot read this picture")
        val degrees = runCatching {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        if (degrees != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
        if (bmp.width > maxWidth) bmp = Bitmap.createScaledBitmap(bmp, maxWidth, bmp.height * maxWidth / bmp.width, true)
        val w = bmp.width
        val h = bmp.height
        val argb = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        // Luma (ITU-R BT.601 weights), integer maths.
        val gray = ByteArray(w * h) { i ->
            val c = argb[i]
            ((((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000).toByte()
        }
        return Gray(gray, w, h)
    }

    /** Grey pixels (0..255, one byte each) as a PNG file. */
    fun savePng(gray: ByteArray, width: Int, height: Int, file: File): File {
        val argb = IntArray(width * height) { i -> val v = gray[i].toInt() and 0xFF; (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        val bmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    /**
     * Copies a scan into the phone's Pictures/PhoneNix folder (Android 10+: MediaStore, no permission needed).
     * Returns null when saved, otherwise the reason.
     */
    fun saveToGallery(ctx: Context, file: File): String? {
        if (Build.VERSION.SDK_INT < 29) return "saving needs Android 10 or newer"
        val video = file.extension.lowercase() == "mp4"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, when (file.extension.lowercase()) { "jpg", "jpeg" -> "image/jpeg"; "mp4" -> "video/mp4"; else -> "image/png" })
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/PhoneNix" else "Pictures/PhoneNix")
        }
        val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ctx.contentResolver.insert(collection, values) ?: return "could not save"
        ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: return "could not save"
        return null
    }

    /**
     * Activity export: a text file (CSV or TXT) into Downloads/PhoneNix (Android 10+: MediaStore, no permission needed).
     * Returns null when saved, otherwise the reason.
     */
    /** Files already copied to Downloads, so opening and then sharing a PDF doesn't save it twice. */
    private val published = java.util.concurrent.ConcurrentHashMap<String, android.net.Uri>()

    /**
     * Copies [file] into Downloads/PhoneNix (once) and returns its content URI, which other apps can be given to open
     * or share it. Android 10+ (MediaStore, no permission needed).
     */
    fun publish(ctx: Context, file: File, mime: String): android.net.Uri {
        published[file.path]?.let { return it }
        check(Build.VERSION.SDK_INT >= 29) { "saving needs Android 10 or newer" }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/PhoneNix")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("could not save")
        ctx.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("could not save")
        published[file.path] = uri
        return uri
    }

    fun saveToDownloads(ctx: Context, name: String, mime: String, text: String): String? {
        if (Build.VERSION.SDK_INT < 29) return "saving needs Android 10 or newer: use Share instead"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/PhoneNix")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return "could not save"
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: return "could not save"
        return null
    }
}
