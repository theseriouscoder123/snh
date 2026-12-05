package dev.snh26.devicemesh.engine

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import dev.snh26.mesh.job.Ocr
import java.io.File
import kotlin.math.roundToInt

/**
 * Document scanner, last step: the scanned pages as one searchable PDF. Each page is the black-and-white scan with the
 * recognised text laid over it, invisible but selectable and searchable (the same idea as a scanner's "PDF with OCR").
 * Android's own PdfDocument writes it: no extra library.
 */
object DocPdf {
    /** A4 width in PDF points; each page keeps its own proportions. */
    private const val PAGE_WIDTH = 595

    fun write(scans: List<File>, texts: List<Ocr.PageText?>, out: File): File {
        val doc = PdfDocument()
        // Why alpha 1 and not 0: a fully transparent draw is skipped before it reaches the PDF, so the text would be lost.
        // 1/255 black is invisible on the page but is still real text in the file.
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF; color = Color.argb(1, 0, 0, 0) }
        val measure = Paint().apply { typeface = Typeface.SANS_SERIF; textSize = 100f }
        try {
            scans.forEachIndexed { i, f ->
                val bmp = BitmapFactory.decodeFile(f.path) ?: error("cannot read ${f.name}")
                val ph = (bmp.height * PAGE_WIDTH.toFloat() / bmp.width).roundToInt()
                val page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, ph, i + 1).create())
                page.canvas.drawBitmap(bmp, null, RectF(0f, 0f, PAGE_WIDTH.toFloat(), ph.toFloat()), null)
                texts.getOrNull(i)?.takeIf { it.width > 0 }?.let { t ->
                    val scale = PAGE_WIDTH.toFloat() / t.width
                    t.lines.forEach { line ->
                        val p = Ocr.place(line, scale) { s -> measure.measureText(s) / 100f }
                        paint.textSize = p.fontSize
                        paint.textScaleX = p.stretch
                        page.canvas.drawText(line.text, p.x, p.baseline, paint)
                    }
                }
                doc.finishPage(page)
                bmp.recycle()
            }
            out.outputStream().use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
        return out
    }
}
