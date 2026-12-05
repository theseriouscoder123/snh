package dev.snh26.mesh.job

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Document scanner, step two: text recognition, one page per task, on every phone that can run it (ML Kit's on-device
 * Latin text model). The input is the finished black-and-white page as a PNG (small on the radio: mostly white); the
 * output is each line of text with its box in page pixels, so the host can lay an invisible text layer over the scan
 * and make a searchable PDF.
 *
 * Text recognition is heavy work (hundreds of ms to seconds per page) compared to the black-and-white step, so this is
 * where several phones can really beat one.
 */
object Ocr {
    const val KIND = "ocr"

    /** One line of text and its box (left, top, right, bottom) in the page's pixels. */
    @Serializable
    data class Line(val text: String, val l: Int, val t: Int, val r: Int, val b: Int)

    /** What one phone read on one page. [ms] = recognition time on that phone; [error] when it failed. */
    @Serializable
    data class PageText(val width: Int, val height: Int, val lines: List<Line>, val ms: Long = 0, val error: String? = null) {
        val words: Int get() = lines.sumOf { l -> l.text.split(' ').count { it.isNotBlank() } }
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(p: PageText): ByteArray = json.encodeToString(PageText.serializer(), p).encodeToByteArray()
    fun decode(b: ByteArray): PageText = json.decodeFromString(PageText.serializer(), b.decodeToString())

    /** One task per page; [pngs] in page order, results come back in the same order. */
    fun job(id: String, pngs: List<ByteArray>): MeshJob = MeshJob(id, KIND, pngs)

    /** All pages as plain text, lines top to bottom, pages separated (for "copy text" and the .txt next to the PDF). */
    fun plainText(pages: List<PageText>): String = pages.mapIndexed { i, p ->
        val body = p.lines.sortedWith(compareBy({ it.t }, { it.l })).joinToString("\n") { it.text }
        "--- Page ${i + 1} ---\n$body"
    }.joinToString("\n\n")

    /**
     * Where to place a line in a PDF page drawn at [scale] points per pixel: baseline position, font size and the
     * horizontal stretch that makes the text exactly as wide as its box (so a search hit highlights the right words).
     * [measure] = the width of the text at font size 1 in the PDF font.
     */
    data class Placement(val x: Float, val baseline: Float, val fontSize: Float, val stretch: Float)

    fun place(line: Line, scale: Float, measure: (String) -> Float): Placement {
        val h = (line.b - line.t).coerceAtLeast(1) * scale
        val w = (line.r - line.l).coerceAtLeast(1) * scale
        val size = h * 0.85f // a line box holds ascenders and descenders; the font size is a bit less than its height
        val natural = measure(line.text) * size
        val stretch = if (natural > 0f) (w / natural).coerceIn(0.2f, 5f) else 1f
        // The baseline sits about a fifth of the box above its bottom (room for descenders).
        return Placement(line.l * scale, line.b * scale - h * 0.2f, size, stretch)
    }
}
