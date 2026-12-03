package dev.snh26.mesh

import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.ItemResult
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Feature #8: every finished task says when it was sent and why its phone got it, and the explanation matches what the
 * scheduler really did. env=fake.
 */
class WhyTest {
    private val secret = MeshSecret("482913")

    /** C coordinates (no compute). FAST 100 ms, SLOW 400 ms per task; NOPE can't run "work". */
    private class Mesh(val c: Coordinator, val done: MutableList<StageDone>, val nodes: Map<String, MeshNode>)

    private fun TestScope.mesh(
        speeds: Map<String, Long> = mapOf("FAST" to 100, "SLOW" to 400),
        config: MeshConfig = MeshConfig(),
        failOnce: String? = null,
    ): Mesh {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 20, latencyJitterMs = 0))
        val done = mutableListOf<StageDone>()
        val c = Coordinator(net.node("C"), backgroundScope, secret, config, clock, "fake", onTaskDone = { done += it })
        c.start()
        val nodes = mutableMapOf<String, MeshNode>()
        var failed = false
        for ((name, ms) in speeds) {
            val ex = TaskExecutor { input ->
                delay(ms)
                if (name == failOnce && !failed) { failed = true; throw IllegalStateException("boom") }
                input
            }
            nodes[name] = MeshNode(net.node(name), backgroundScope, secret,
                { Capabilities(4, 4096, false, false, 80, false, "fake", listOf("work", "other")) },
                mapOf("work" to ex, "other" to ex), config, clock).also { it.startWorker() }
        }
        nodes["NOPE"] = MeshNode(net.node("NOPE"), backgroundScope, secret,
            { Capabilities(4, 4096, false, false, 80, false, "fake", listOf("other")) }, emptyMap(), config, clock).also { it.startWorker() }
        return Mesh(c, done, nodes)
    }

    private fun inputs(n: Int) = List(n) { byteArrayOf(it.toByte()) }

    @Test
    fun everyTaskSaysWhyItsPhoneGotIt_andTheChosenPhoneReallyHadTheEarliestEstimate() = runTest {
        val m = mesh(config = MeshConfig(speculation = false))
        advanceTimeBy(2_000)
        val job = async { m.c.runPipeline("j", listOf(Stage("work")), inputs(30)) }
        advanceTimeBy(30_000)
        job.await()
        assertEquals(30, m.done.size)
        for (d in m.done) {
            val why = assertNotNull(d.why, "task ${d.item} has an explanation")
            val sent = assertNotNull(d.sentAt)
            assertTrue(d.at - sent >= d.computeMs, "the bar covers the compute time")
            assertEquals(d.phone, why.options.single { it.chosen }.phone, "explains the phone that actually ran it")
            assertEquals("can't run work", why.options.single { it.phone == "NOPE" }.note)
            if (why.reason.startsWith("Earliest")) {
                val chosen = why.options.single { it.chosen }.estMs!!
                val free = why.options.filter { !it.chosen && it.estMs != null && !it.note.startsWith("busy") }
                assertTrue(free.all { chosen <= it.estMs!! }, "chosen $chosen vs ${free.map { it.phone to it.estMs }}")
            }
        }
        // Once speeds are learned, FAST does most of the work, and the notes show the learned speeds.
        val late = m.done.last().why!!
        assertTrue(late.options.any { it.phone == "SLOW" && "~400 ms per task" in it.note }, late.toString())
        assertTrue(m.done.count { it.phone == "FAST" } > m.done.count { it.phone == "SLOW" })
        println("WHY example: ${late.reason} | ${late.options.joinToString(" | ") { "${it.phone}: ${it.estMs} ${it.note}" }}")
    }

    @Test
    fun pinnedStages_retries_andBackupCopies_sayWhy() = runTest {
        val m = mesh(failOnce = "FAST", config = MeshConfig(speculation = false)) // no backup copy to finish it first
        advanceTimeBy(2_000)
        val job = async { m.c.runPipeline("j", listOf(Stage("work"), Stage("other", pinTo = "SLOW")), inputs(4)) }
        advanceTimeBy(30_000)
        job.await()
        val reasons = m.done.map { it.why!!.reason }
        assertTrue(m.done.filter { it.stage == 1 }.all { it.why!!.reason == "This stage is pinned to SLOW" }, reasons.toString())
        assertTrue(reasons.any { it.startsWith("Retry after it failed on FAST") }, reasons.toString())

        // A backup copy says whose task it copied and why.
        val s = mesh(speeds = mapOf("FAST" to 100, "SLOW" to 3_000))
        advanceTimeBy(2_000)
        // Warm-up job: until SLOW finishes a task, its speed is a guess (the median of the others), so nobody looks slow.
        val warm = async { s.c.runPipeline("warm", listOf(Stage("work")), inputs(6)) }
        advanceTimeBy(30_000)
        warm.await()
        s.done.clear()
        val job2 = async { s.c.runPipeline("k", listOf(Stage("work")), inputs(6)) }
        advanceTimeBy(30_000)
        job2.await()
        val backup = s.done.mapNotNull { it.why }.firstOrNull { it.reason.startsWith("Backup copy: SLOW") }
        assertNotNull(backup, s.done.map { it.why?.reason }.toString())
        assertEquals("already has it (the original copy)", backup.options.single { it.phone == "SLOW" }.note)
    }

    @Test
    fun aPhoneThatSubmittedTheJob_getsTheTimingAndTheWhyToo() = runTest {
        val m = mesh()
        advanceTimeBy(2_000)
        val got = mutableListOf<ItemResult>()
        val job = async { m.nodes.getValue("SLOW").submit("s", listOf(Stage("work")), inputs(6)) { _, _, info -> got += info } }
        advanceTimeBy(30_000)
        job.await()
        assertEquals(6, got.size)
        assertTrue(got.all { it.why != null && it.startMs >= 0 && it.endMs >= it.startMs + it.computeMs }, got.toString())
    }
}
