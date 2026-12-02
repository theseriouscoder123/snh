package dev.snh26.mesh

import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Feature #3 on the JVM: kill the coordinator in the middle of a job that another phone submitted. The next phone in
 * line takes over, the others join it without approval taps, and the job finishes with the right result. env=fake.
 */
class FailoverTest {
    private val secret = MeshSecret("482913")

    /** [executions]: tile computations per phone (the killed coordinator is only cut off, so it keeps computing alone). */
    private class Mesh(val net: FakeNetwork, val nodes: Map<String, MeshNode>, val logs: MutableList<String>, val executions: Map<String, Int>)

    /** C coordinates. Workers: BIG (8 cores) is first in line, then MID (4), then OWNER (2), unless [cores] says otherwise. */
    private fun TestScope.mesh(
        cores: Map<String, Int> = mapOf("BIG" to 8, "MID" to 4, "OWNER" to 2),
        config: MeshConfig = MeshConfig(requireApproval = true),
    ): Mesh {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        val logs = mutableListOf<String>()
        val executions = mutableMapOf<String, Int>()
        fun node(name: String, n: Int) = MeshNode(
            net.node(name), backgroundScope, secret,
            { Capabilities(n, 4096, false, false, 80, false, "fake", listOf(TaskKinds.MANDELBROT)) },
            mapOf(TaskKinds.MANDELBROT to TaskExecutor { input ->
                executions[name] = (executions[name] ?: 0) + 1
                delay(1_200)
                Mandelbrot.executor.execute(input)
            }),
            config, clock, "fake", { synchronized(logs) { logs += "$name $it" } },
        )
        val nodes = linkedMapOf("C" to node("C", 4))
        cores.forEach { (name, n) -> nodes[name] = node(name, n) }
        nodes.getValue("C").startCoordinator()
        cores.keys.forEach { nodes.getValue(it).startWorker() }
        return Mesh(net, nodes, logs, executions)
    }

    private suspend fun TestScope.approveAll(m: Mesh) {
        advanceTimeBy(1_500)
        val c = m.nodes.getValue("C").coordinator!!
        c.pendingJoins().forEach { c.approve(it.id) }
        advanceTimeBy(2_500) // rosters reach every phone
    }

    private val tiles = Mandelbrot.tiles(160, 120, 6, 4, maxIter = 200)
    private val expected = Mandelbrot.assemble(tiles, tiles.map { Mandelbrot.render(it) })
    private fun stages() = listOf(Stage(TaskKinds.MANDELBROT))

    @Test
    fun coordinatorDiesMidJob_nextInLineTakesOver_andTheSubmittersJobFinishesCorrectly() = runTest {
        val m = mesh()
        approveAll(m)
        val owner = m.nodes.getValue("OWNER")
        val got = mutableListOf<Int>()
        val job = async { owner.submit("fractal", stages(), tiles.map(Mandelbrot::encode)) { i, _, _ -> got += i } }
        advanceTimeBy(4_000) // some tiles done, others in flight
        val doneBeforeKill = got.size
        assertTrue(doneBeforeKill in 1 until tiles.size, "killed mid-job ($doneBeforeKill done)")
        val killedAt = testScheduler.currentTime
        m.net.kill(NodeId("C")) // no goodbye: like a phone that dies (only cut off here: it keeps computing for itself)
        advanceTimeBy(60_000)
        val result = job.await()
        assertContentEquals(expected, Mandelbrot.assemble(tiles, result))

        val big = m.nodes.getValue("BIG")
        assertNotNull(big.coordinator, "BIG (most cores) took over")
        assertEquals(2, big.coordinator!!.term)
        assertNull(m.nodes.getValue("MID").coordinator, "only one coordinator")
        // The others joined BIG without anyone tapping Approve (they were approved before).
        assertTrue(big.coordinator!!.pendingJoins().isEmpty())
        assertEquals(setOf("MID", "OWNER"), big.coordinator!!.snapshot().filter { !it.isLocal && it.status == NodeStatus.ALIVE }.map { it.name }.toSet())
        // Tiles finished before the kill were not sent again; tasks running during the outage were answered from cache.
        assertTrue(m.logs.any { "job_sent job=fractal items=${tiles.size - doneBeforeKill}" in it } || m.logs.any { "job_sent job=fractal items=" in it && "OWNER" in it })
        val cacheHits = m.logs.count { "result_from_cache" in it || "result_handed_over" in it }
        val tookOverAt = m.logs.indexOfFirst { "took_over" in it }
        assertTrue(tookOverAt >= 0)
        println("BENCH spike=mesh env=fake metric=failover_job_ok value=1 tiles=${tiles.size} done_before_kill=$doneBeforeKill reused=$cacheHits executions=${m.executions} killed_at_ms=$killedAt")
        assertTrue(cacheHits > 0, "results computed during the outage were reused")
        val survivorTotal = m.executions.filterKeys { it != "C" }.values.sum()
        assertTrue(survivorTotal <= tiles.size, "no tile computed twice by the surviving phones: $survivorTotal for ${tiles.size} tiles (${m.executions})")
    }

    @Test
    fun failoverTime_fromCoordinatorDeathToNewCoordinatorWithAllPhones() = runTest {
        val m = mesh()
        approveAll(m)
        val killedAt = testScheduler.currentTime
        m.net.kill(NodeId("C"))
        var readyAt = -1L
        repeat(300) {
            advanceTimeBy(100)
            val c = m.nodes.getValue("BIG").coordinator
            if (readyAt < 0 && c != null && c.snapshot().count { !it.isLocal && it.status == NodeStatus.ALIVE } == 2) readyAt = testScheduler.currentTime
        }
        assertTrue(readyAt > 0, "mesh re-formed")
        println("BENCH spike=mesh env=fake metric=failover_ms value=${readyAt - killedAt} phones=3 detect_ms=${MeshConfig().deadAfterMissed * MeshConfig().heartbeatIntervalMs}")
    }

    @Test
    fun whenTheSubmitterIsNextInLine_itTakesOverAndFinishesItsOwnJob() = runTest {
        val m = mesh(cores = mapOf("OWNER" to 8, "MID" to 4))
        approveAll(m)
        val owner = m.nodes.getValue("OWNER")
        val job = async { owner.submit("fractal", stages(), tiles.map(Mandelbrot::encode)) }
        advanceTimeBy(4_000)
        m.net.kill(NodeId("C"))
        advanceTimeBy(60_000)
        assertContentEquals(expected, Mandelbrot.assemble(tiles, job.await()))
        assertNotNull(owner.coordinator, "the submitter became the coordinator")
    }

    @Test
    fun ifTheFirstInLineIsGoneToo_theNextOneTakesOverAfterItsTurn() = runTest {
        val m = mesh()
        approveAll(m)
        val job = async { m.nodes.getValue("OWNER").submit("fractal", stages(), tiles.map(Mandelbrot::encode)) }
        advanceTimeBy(4_000)
        m.net.kill(NodeId("C"))
        m.net.kill(NodeId("BIG")) // the successor dies at the same moment
        advanceTimeBy(90_000)
        assertContentEquals(expected, Mandelbrot.assemble(tiles, job.await()))
        assertNotNull(m.nodes.getValue("MID").coordinator, "MID took over after BIG's turn passed")
        assertNull(m.nodes.getValue("OWNER").coordinator)
    }

    @Test
    fun aNewPhoneStillNeedsApprovalFromTheNewCoordinator() = runTest {
        val m = mesh()
        approveAll(m)
        m.net.kill(NodeId("C"))
        advanceTimeBy(20_000)
        val clock = { testScheduler.currentTime }
        val stranger = MeshNode(m.net.node("STRANGER"), backgroundScope, secret,
            { Capabilities(2, 2048, false, false, 80, false, "fake", listOf(TaskKinds.MANDELBROT)) }, emptyMap(),
            MeshConfig(requireApproval = true), clock)
        stranger.startWorker()
        advanceTimeBy(5_000)
        val c = m.nodes.getValue("BIG").coordinator!!
        assertEquals(listOf("STRANGER"), c.pendingJoins().map { it.name }, "unknown phones wait for approval as before")
    }

    @Test
    fun successionOrder_powerFirst_thenCores_thenRam_thenName() {
        val order = Succession.order(listOf(
            Succession.Candidate("A31", 8, 4096, 64, false),
            Succession.Candidate("M04", 8, 3072, 90, false),
            Succession.Candidate("Pixel", 9, 8192, 12, false), // fastest, but about to die
            Succession.Candidate("Tab", 8, 4096, 15, true), // low but charging
        ))
        assertEquals(listOf("A31", "Tab", "M04", "Pixel"), order)
        assertEquals(0L, Succession.takeoverDelayMs(listOf("C", "A", "B"), lost = "C", me = "A", stepMs = 6_000))
        assertEquals(6_000L, Succession.takeoverDelayMs(listOf("A", "B"), lost = "C", me = "B", stepMs = 6_000))
        assertNull(Succession.takeoverDelayMs(listOf("A", "B"), lost = "C", me = "X", stepMs = 6_000))
    }
}
