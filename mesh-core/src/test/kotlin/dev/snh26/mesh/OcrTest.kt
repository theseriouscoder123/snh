package dev.snh26.mesh

import dev.snh26.mesh.job.Ocr
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Document scanner step two: text recognition shared out page by page, and the PDF text placement. env=fake. */
class OcrTest {
    private val key = MeshSecret("482913")
    private fun caps(vararg kinds: String) =
        Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "fake", kinds = kinds.toList())

    /** Stands in for ML Kit: "reads" the page number written in the first byte, after 1.5 s of virtual time. */
    private val fakeOcr = TaskExecutor { png ->
        delay(1_500)
        Ocr.encode(Ocr.PageText(1000, 1400, listOf(Ocr.Line("page ${png[0]} hello world", 50, 60, 650, 100)), ms = 1_500))
    }

    @Test
    fun pageTextRoundTrips_andCountsWords() {
        val p = Ocr.PageText(800, 1100, listOf(Ocr.Line("Ration card  register", 10, 20, 300, 50), Ocr.Line("Name: A", 10, 60, 200, 90)))
        val back = Ocr.decode(Ocr.encode(p))
        assertEquals(p, back)
        assertEquals(5, back.words)
    }

    @Test
    fun plainText_readsEachPageTopToBottom() {
        val page = Ocr.PageText(100, 100, listOf(Ocr.Line("second", 0, 50, 10, 60), Ocr.Line("first", 0, 10, 10, 20)))
        val text = Ocr.plainText(listOf(page, page))
        assertEquals("--- Page 1 ---\nfirst\nsecond\n\n--- Page 2 ---\nfirst\nsecond", text)
    }

    @Test
    fun placement_stretchesTextToExactlyItsBox() {
        // A font where every character is 0.5 em wide: "abcd" at size 1 is 2.0 wide.
        val p = Ocr.place(Ocr.Line("abcd", 100, 200, 300, 240), scale = 0.5f) { it.length * 0.5f }
        assertEquals(50f, p.x)
        assertEquals(17f, p.fontSize, 0.001f) // box 40 px = 20 pt high, font 85 % of it
        assertEquals(100f, 2.0f * p.fontSize * p.stretch, 0.01f) // 200 px = 100 pt wide
        assertTrue(p.baseline < 240 * 0.5f && p.baseline > 200 * 0.5f, "baseline inside the box")
    }

    @Test
    fun ocrTasksGoOnlyToPhonesThatCanReadText_andComeBackInPageOrder() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake")
        val readers = listOf("A", "B").map { n ->
            Worker(net.node(n), backgroundScope, key, { caps(TaskKinds.HASH, Ocr.KIND) }, mapOf(Ocr.KIND to fakeOcr), clock = clock)
        }
        // Has the code but no text model on this phone (ML Kit failed to start): doesn't advertise the kind.
        val noModel = Worker(net.node("N"), backgroundScope, key, { caps(TaskKinds.HASH) }, mapOf(Ocr.KIND to fakeOcr), clock = clock)
        c.start(); readers.forEach { it.start() }; noModel.start()

        val pages = 6
        val t0 = testScheduler.currentTime
        val results = c.run(Ocr.job("ocr", List(pages) { i -> byteArrayOf(i.toByte(), 1, 2, 3) })).map(Ocr::decode)
        val ms = testScheduler.currentTime - t0

        assertEquals(List(pages) { "page $it hello world" }, results.map { it.lines.single().text })
        assertEquals(0, noModel.tasksExecuted)
        assertTrue(readers.all { it.tasksExecuted > 0 }, "both readers got pages")
        // One phone alone would need pages x 1.5 s; two readers in parallel take well under that (env=fake, virtual time).
        assertTrue(ms < pages * 1_500, "mesh took $ms ms of virtual time for $pages pages")
    }
}
