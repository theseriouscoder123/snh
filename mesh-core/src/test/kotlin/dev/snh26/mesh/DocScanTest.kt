package dev.snh26.mesh

import com.dylibso.chicory.wabt.Wat2Wasm
import dev.snh26.mesh.job.DocScan
import dev.snh26.mesh.plugin.WasmPlugin
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * The "Document scanner" plugin (feature #5's flagship): the WebAssembly code gives exactly the Kotlin reference's
 * output, a page cut into strips gives exactly the same scan as the page in one piece, and the scan really separates
 * ink from paper under a shadow. env=fake (Chicory on the JVM).
 */
class DocScanTest {
    private val plugin by lazy { WasmPlugin(Wat2Wasm.parse(File("../plugins/docscan/plugin.wat"))) }

    /**
     * A synthetic photo of a page: paper that gets darker towards the right (uneven light) with a shadow over the
     * bottom-left, and dark "ink" lines. Returns the grey pixels and which pixels are ink.
     */
    private fun page(w: Int, h: Int): Pair<ByteArray, BooleanArray> {
        val ink = BooleanArray(w * h)
        val gray = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            // Light falls off to the right; a soft shadow (fading in over 30 px, like a real one) covers the bottom-left.
            val shade = 100 * (w / 2 - x).coerceIn(0, 30) / 30 * (y - h / 2).coerceIn(0, 30) / 30
            val paper = 225 - 90 * x / w - shade
            val isInk = (y % 20 in 8..10 && x % 37 < 30) || (x % 53 in 20..22 && y % 20 < 14) // "lines of writing"
            ink[y * w + x] = isInk
            gray[y * w + x] = (if (isInk) paper * 45 / 100 else paper).coerceIn(0, 255).toByte()
        }
        return gray to ink
    }

    @Test
    fun pluginOutput_isByteIdenticalToTheKotlinReference() {
        val (gray, _) = page(160, 120)
        DocScan.strips(120, 4).forEach { s ->
            val input = DocScan.input(gray, 160, s)
            assertContentEquals(DocScan.reference(input), plugin.runBlocking(input), "strip at y=${s.y}")
        }
    }

    @Test
    fun stripsJoinWithoutSeams_sameScanAsThePageInOnePiece() {
        val (gray, _) = page(160, 120)
        val whole = DocScan.reference(DocScan.input(gray, 160, DocScan.strips(120, 1).single()))
        for (n in listOf(2, 3, 7)) {
            val parts = DocScan.strips(120, n).map { plugin.runBlocking(DocScan.input(gray, 160, it)) }
            assertContentEquals(whole, DocScan.assemble(parts), "$n strips")
        }
    }

    @Test
    fun theScanSeparatesInkFromPaper_evenUnderTheShadow() {
        val w = 240; val h = 160
        val (gray, ink) = page(w, h)
        val scan = DocScan.assemble(DocScan.strips(h, 3).map { plugin.runBlocking(DocScan.input(gray, w, it)) })
        var inkBlack = 0; var inkTotal = 0; var paperWhite = 0; var paperTotal = 0
        for (i in scan.indices) {
            val black = scan[i] == 0.toByte()
            if (ink[i]) { inkTotal++; if (black) inkBlack++ } else { paperTotal++; if (!black) paperWhite++ }
        }
        val inkPct = 100 * inkBlack / inkTotal
        val paperPct = 100 * paperWhite / paperTotal
        // No single global threshold can do this: shadowed paper (down to 80) is darker than lit ink (up to 101).
        println("BENCH spike=plugin env=fake metric=docscan_quality ink_black_pct=$inkPct paper_white_pct=$paperPct")
        assertTrue(inkPct >= 95, "ink found: $inkPct%")
        assertTrue(paperPct >= 97, "paper kept white: $paperPct%")
    }

    @Test
    fun stripsCoverEveryRowOnce() {
        for (h in listOf(1, 7, 100, 1601)) for (n in listOf(1, 3, 8)) {
            val s = DocScan.strips(h, n)
            assertTrue(s.sumOf { it.rows } == h && s.zipWithNext().all { (a, b) -> a.y + a.rows == b.y }, "h=$h n=$n")
        }
    }

    @Test
    fun wholePageTasks_matchTheStripScan_forPagesOfDifferentSizes() {
        val pages = listOf(160 to 120, 97 to 211, 240 to 160).map { (w, h) -> DocScan.Page(page(w, h).first, w, h) }
        val job = DocScan.pagesJob("pages", pages)
        assertTrue(job.kind == DocScan.KIND && job.inputs.size == pages.size)
        pages.zip(job.inputs).forEach { (p, input) ->
            val out = plugin.runBlocking(input)
            assertContentEquals(DocScan.reference(input), out, "page ${p.width}x${p.height}")
            // Whole page in one task == the same page cut into strips: either mode gives the same scan.
            val strips = DocScan.assemble(DocScan.strips(p.height, 3).map { plugin.runBlocking(DocScan.input(p.gray, p.width, it)) })
            assertContentEquals(strips, out, "page ${p.width}x${p.height} vs strips")
        }
    }
}
