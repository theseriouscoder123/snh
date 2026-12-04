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
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The coordinator's controls during a session: closing the mesh for everyone (nobody takes over, everyone deletes
 * what they hold) and switching approval on/off after the mesh started. env=fake.
 */
class MeshControlTest {
    private val secret = MeshSecret("482913")

    private class Mesh(val net: FakeNetwork, val nodes: Map<String, MeshNode>, val closed: MutableSet<String>)

    private fun TestScope.mesh(workers: List<String>, approval: Boolean, startWorkers: Boolean = true): Mesh {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        val closed = mutableSetOf<String>()
        fun node(name: String, cores: Int) = MeshNode(
            net.node(name), backgroundScope, secret,
            { Capabilities(cores, 4096, false, false, 80, false, "fake", listOf(TaskKinds.MANDELBROT)) },
            mapOf(TaskKinds.MANDELBROT to TaskExecutor { delay(1_000); Mandelbrot.executor.execute(it) }),
            MeshConfig(requireApproval = approval), clock, "fake",
            onClosed = { closed += name },
        )
        val nodes = linkedMapOf("C" to node("C", 4))
        workers.forEachIndexed { i, w -> nodes[w] = node(w, 8 - i) }
        nodes.getValue("C").startCoordinator()
        if (startWorkers) workers.forEach { nodes.getValue(it).startWorker() }
        return Mesh(net, nodes, closed)
    }

    private fun alive(c: Coordinator) = c.snapshot().filter { !it.isLocal && it.status == NodeStatus.ALIVE }.map { it.name }.toSet()

    @Test
    fun closingTheMesh_everyWorkerStopsDeletesItsDataAndNobodyTakesOver() = runTest {
        val m = mesh(listOf("A", "B"), approval = false)
        advanceTimeBy(3_000)
        val c = m.nodes.getValue("C").coordinator!!
        assertEquals(setOf("A", "B"), alive(c))
        // A job is running when the user closes the mesh.
        val tiles = Mandelbrot.tiles(80, 60, 4, 3, maxIter = 100)
        backgroundScope.async { m.nodes.getValue("A").submit("f", listOf(Stage(TaskKinds.MANDELBROT)), tiles.map(Mandelbrot::encode)) }
        advanceTimeBy(1_500)

        c.closeMesh()
        advanceTimeBy(500)
        m.net.kill(NodeId("C")) // the host stops the coordinator's radio right after
        advanceTimeBy(60_000) // far beyond the takeover turns (3 s grace + 6 s per place)

        assertEquals(setOf("A", "B"), m.closed, "both workers were told")
        listOf("A", "B").forEach { w ->
            val node = m.nodes.getValue(w)
            assertNull(node.coordinator, "$w did not take over")
            assertEquals(Worker.State.CLOSED, node.worker!!.state)
            assertEquals(Worker.HeldData(0, 0, 0), node.worker!!.heldData(), "$w deleted everything it held")
        }
    }

    @Test
    fun withoutClosing_theSameExitLeadsToATakeover() = runTest {
        // Control for the test above: a coordinator that just disappears is replaced.
        val m = mesh(listOf("A", "B"), approval = false)
        advanceTimeBy(3_000)
        m.net.kill(NodeId("C"))
        advanceTimeBy(30_000)
        assertTrue(m.nodes.getValue("A").coordinator != null, "A (first in line) took over")
        assertTrue(m.closed.isEmpty())
    }

    @Test
    fun switchingApprovalOff_admitsThePhonesAlreadyWaiting_andNewOnesJoinStraightAway() = runTest {
        val m = mesh(listOf("A", "B"), approval = true, startWorkers = false)
        val c = m.nodes.getValue("C").coordinator!!
        m.nodes.getValue("A").startWorker()
        advanceTimeBy(3_000)
        assertEquals(listOf("A"), c.pendingJoins().map { it.name }, "A waits for approval")
        assertTrue(alive(c).isEmpty())

        c.setRequireApproval(false)
        advanceTimeBy(2_000)
        assertEquals(setOf("A"), alive(c), "the waiting phone was admitted")

        m.nodes.getValue("B").startWorker()
        advanceTimeBy(3_000)
        assertEquals(setOf("A", "B"), alive(c), "a new phone joined without a tap")
        assertTrue(c.pendingJoins().isEmpty())
    }

    @Test
    fun switchingApprovalBackOn_newPhonesWaitAgain_andTheSettingSurvivesAFailover() = runTest {
        val m = mesh(listOf("A", "B", "D"), approval = false, startWorkers = false)
        val c = m.nodes.getValue("C").coordinator!!
        m.nodes.getValue("A").startWorker()
        m.nodes.getValue("B").startWorker()
        advanceTimeBy(3_000)
        c.setRequireApproval(true)
        m.nodes.getValue("D").startWorker()
        advanceTimeBy(3_000)
        assertEquals(listOf("D"), c.pendingJoins().map { it.name }, "D waits now")
        assertEquals(setOf("A", "B"), alive(c), "phones already in stay in")

        m.net.kill(NodeId("C"))
        advanceTimeBy(30_000)
        val successor = m.nodes.getValue("A").coordinator!!
        assertTrue(successor.requireApproval, "the successor kept approval on")
    }
}
