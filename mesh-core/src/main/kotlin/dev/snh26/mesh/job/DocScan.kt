package dev.snh26.mesh.job

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Feature #5's flagship plugin, the host side: a photo of a page becomes a black-and-white scan, cut into horizontal
 * strips so every phone with the "Document scanner" plugin cleans part of the page. The algorithm itself is in the
 * plugin (plugins/docscan/plugin.wat); [reference] is the same algorithm in Kotlin, used by tests to prove the plugin
 * output is byte-identical, and to show what the plugin computes.
 *
 * Two ways to split the work:
 * - one page: cut into strips ([job]), so several phones clean one page. Good to watch; but a page is little work,
 *   so the radio round trips can cost more than the split saves.
 * - several pages ([pagesJob]): one whole page per task, so each phone cleans whole pages. Real parallel work (a
 *   register, a stack of forms).
 *
 * Each strip carries [radius] rows of its neighbours above and below, so a pixel near a strip edge sees the same
 * square as it would in the whole page: the assembled scan is identical to processing the page in one piece.
 */
object DocScan {
    const val PLUGIN_ID = "docscan"
    const val KIND = "plugin.$PLUGIN_ID"

    /** Square half-size: a 25 x 25 px neighbourhood, wider than a handwriting stroke on a ~1200 px wide page. */
    const val RADIUS = 12

    /** A pixel is ink if it is this many percent darker than its neighbourhood. */
    const val DARKER_PCT = 12

    data class Strip(val y: Int, val rows: Int, val padTop: Int, val padBottom: Int)

    /** Cuts an image [height] rows high into about [count] strips. */
    fun strips(height: Int, count: Int, radius: Int = RADIUS): List<Strip> {
        val n = count.coerceIn(1, height)
        val base = height / n
        val extra = height % n
        var y = 0
        return List(n) { i ->
            val rows = base + if (i < extra) 1 else 0
            Strip(y, rows, minOf(radius, y), minOf(radius, height - (y + rows))).also { y += rows }
        }
    }

    /** One task's input: the header and the strip's grey pixels with its padding rows (see plugin.wat). */
    fun input(gray: ByteArray, width: Int, s: Strip, radius: Int = RADIUS, darkerPct: Int = DARKER_PCT): ByteArray {
        val from = (s.y - s.padTop) * width
        val to = (s.y + s.rows + s.padBottom) * width
        return ByteBuffer.allocate(24 + (to - from)).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(width).putInt(s.rows).putInt(s.padTop).putInt(s.padBottom).putInt(radius).putInt(darkerPct)
            .put(gray, from, to - from).array()
    }

    fun job(id: String, gray: ByteArray, width: Int, height: Int, strips: Int): MeshJob {
        require(gray.size == width * height) { "image is ${gray.size} bytes, expected ${width * height}" }
        return MeshJob(id, KIND, strips(height, strips).map { input(gray, width, it) })
    }

    /** A page in grey, one byte per pixel. */
    class Page(val gray: ByteArray, val width: Int, val height: Int) {
        init { require(gray.size == width * height) { "image is ${gray.size} bytes, expected ${width * height}" } }
    }

    /** A whole page as one task: one "strip" with every row and no padding (the plugin needs no other format). */
    fun wholePage(p: Page): ByteArray = input(p.gray, p.width, Strip(0, p.height, 0, 0))

    /** Several pages, one task each; the outputs come back in page order, each width * height bytes. */
    fun pagesJob(id: String, pages: List<Page>): MeshJob = MeshJob(id, KIND, pages.map(::wholePage))

    /** Stitches the strips' outputs (in order) back into one page. */
    fun assemble(outputs: List<ByteArray>): ByteArray {
        val out = ByteArray(outputs.sumOf { it.size })
        var at = 0
        outputs.forEach { it.copyInto(out, at); at += it.size }
        return out
    }

    /** The plugin's algorithm in Kotlin (same integer maths, so the outputs must match byte for byte). */
    fun reference(input: ByteArray): ByteArray {
        val b = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        val w = b.int; val rows = b.int; val pt = b.int; val pb = b.int; val r = b.int; val k = b.int
        val h = pt + rows + pb
        val px = IntArray(w * h) { input[24 + it].toInt() and 0xFF }
        val w1 = w + 1
        val ii = IntArray(w1 * (h + 1))
        for (y in 1..h) {
            var rowSum = 0
            for (x in 1..w) {
                rowSum += px[(y - 1) * w + x - 1]
                ii[y * w1 + x] = ii[(y - 1) * w1 + x] + rowSum
            }
        }
        val out = ByteArray(w * rows)
        for (y in 0 until rows) {
            val yy = y + pt
            val y0 = maxOf(yy - r, 0); val y1 = minOf(yy + r, h - 1)
            for (x in 0 until w) {
                val x0 = maxOf(x - r, 0); val x1 = minOf(x + r, w - 1)
                val sum = ii[(y1 + 1) * w1 + x1 + 1] - ii[y0 * w1 + x1 + 1] - ii[(y1 + 1) * w1 + x0] + ii[y0 * w1 + x0]
                val cnt = (y1 - y0 + 1) * (x1 - x0 + 1)
                out[y * w + x] = if (px[yy * w + x] * 100 * cnt < sum * (100 - k)) 0 else 255.toByte()
            }
        }
        return out
    }
}
