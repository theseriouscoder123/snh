package dev.snh26.mesh

import dev.snh26.mesh.job.HashTileExecutor
import dev.snh26.mesh.job.SimulatedCostExecutor
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The four Block-1 tests from docs/04-spike-devicemesh.md, plus a security test.
 * All timing is VIRTUAL time on the FakeNetwork. Printed numbers are tagged env=fake: they describe the
 * simulated network parameters below, not real phones.
 */
class MeshJobTest {
    private val goodKey = MeshSecret("482913")
    private val inner = HashTileExecutor(rounds = 50)
    private val costMs = 400L
    private val tiles = 24

    private fun caps() = Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "wifi")
    private fun newJob() = TileJob("job1", Random(1).nextBytes(tiles * 64 * 1024), tiles)
    private val benchOnly: (String) -> Unit = { if (it.startsWith("BENCH")) println(it) }

    private class Mesh(val net: FakeNetwork, val coordinator: Coordinator, val workers: Map<NodeId, Worker>)

    /**
     * [workerCosts] = simulated ms per tile for each worker (default: all [costMs]).
     * [localCostMs] = if set, the coordinator computes too at this speed.
     */
    private fun TestScope.mesh(
        workerCount: Int = 0,
        net: FakeNetwork.Config,
        seed: Long = 7,
        rogueKey: MeshSecret? = null,
        workerCosts: List<Long> = List(workerCount) { costMs },
        localCostMs: Long? = null,
        config: MeshConfig = MeshConfig(),
    ): Mesh {
        val clock = { testScheduler.currentTime }
        val network = FakeNetwork(backgroundScope, clock, net, seed)
        val local = localCostMs?.let { LocalCompute(caps(), SimulatedCostExecutor(it, inner)) }
        val c = Coordinator(network.node("C"), backgroundScope, goodKey, config, clock, "fake", benchOnly, local)
        val workers = workerCosts.withIndex().associate { (i, cost) ->
            val t = network.node("W${i + 1}")
            t.localId to Worker(t, backgroundScope, goodKey, ::caps, SimulatedCostExecutor(cost, inner), config, clock = clock)
        }.toMutableMap()
        if (rogueKey != null) {
            val t = network.node("ROGUE")
            workers[t.localId] = Worker(t, backgroundScope, rogueKey, ::caps, SimulatedCostExecutor(costMs, inner), clock = clock)
        }
        c.start()
        workers.values.forEach { it.start() }
        return Mesh(network, c, workers)
    }

    private suspend fun expected() = newJob().runLocally(inner)

    @Test
    fun fourNodesNoFaults_resultEqualsSingleNode() = runTest {
        val m = mesh(workerCount = 3, net = FakeNetwork.Config())
        val result = m.coordinator.runJob(newJob())

        assertEquals(expected(), result)
        assertTrue(m.coordinator.events.none { it is CoordinatorEvent.NodeDead })
        assertEquals(3, m.coordinator.tasksCompletedBy().size, "every worker should get work")
    }

    @Test
    fun workerKilledMidJob_withSpeculation_finishesBeforeDeathIsDeclared() = runTest {
        // Default config: when the killed phone turns SUSPECT (3 missed heartbeats), idle phones copy its tasks,
        // so the job doesn't have to wait for the DEAD verdict (5 missed).
        val m = mesh(workerCount = 3, net = FakeNetwork.Config())
        val victim = NodeId("W2")
        val result = async { m.coordinator.runJob(newJob()) }
        advanceTimeBy(1_500)
        val killedAt = currentTime
        m.net.kill(victim)

        assertEquals(expected(), result.await())
        val finishedAfterKill = currentTime - killedAt
        assertTrue(m.coordinator.events.any { it is CoordinatorEvent.TaskSpeculated && it.original == victim })
        advanceTimeBy(10_000) // detection still happens afterwards
        val dead = m.coordinator.events.filterIsInstance<CoordinatorEvent.NodeDead>().single()
        assertTrue(dead.at - killedAt > finishedAfterKill, "job should finish before the death verdict")
        println("BENCH spike=mesh env=fake metric=job_done_after_kill_ms value=$finishedAfterKill speculation=on")
    }

    @Test
    fun workerKilledMidJob_jobCompletesViaMigration() = runTest {
        // Pure migration path (speculation off): the dead phone's tasks are re-queued once it's declared DEAD.
        val m = mesh(workerCount = 3, net = FakeNetwork.Config(), config = MeshConfig(speculation = false))
        val victim = NodeId("W2")
        val result = async { m.coordinator.runJob(newJob()) }

        advanceTimeBy(1_500) // workers joined and busy
        val killedAt = currentTime
        m.net.kill(victim) // silent, like airplane mode: only missed heartbeats reveal it

        assertEquals(expected(), result.await())
        val dead = m.coordinator.events.filterIsInstance<CoordinatorEvent.NodeDead>().single()
        val recovered = m.coordinator.events.filterIsInstance<CoordinatorEvent.RecoveryComplete>().single()
        assertEquals(victim, dead.node)
        assertTrue(dead.reassigned > 0, "victim should have had work in flight")

        val detectMs = dead.at - killedAt
        val recoveryMs = recovered.at - dead.at
        println("BENCH spike=mesh env=fake metric=failover_detect_ms value=$detectMs hb_ms=1000 dead_after=5")
        println("BENCH spike=mesh env=fake metric=failover_recovery_ms value=$recoveryMs reassigned=${dead.reassigned} cost_ms=$costMs")
        // Dead after 5 missed 1 s heartbeats, counted from the LAST heartbeat (0-1 s before the kill), plus a 100 ms tick.
        assertTrue(detectMs in 4_000..5_200, "detect=$detectMs")
    }

    @Test
    fun tenPercentMessageDrop_jobStillCompletes() = runTest {
        val m = mesh(workerCount = 3, net = FakeNetwork.Config(dropProbability = 0.10))
        val result = m.coordinator.runJob(newJob())

        assertEquals(expected(), result)
        val retries = m.coordinator.events.count { it is CoordinatorEvent.TaskRetried }
        println("BENCH spike=mesh env=fake metric=retries_at_10pct_drop value=$retries dropped=${m.net.dropped} delivered=${m.net.delivered}")
        assertTrue(m.net.dropped > 0)
        assertTrue(retries > 0, "drops of assignments/results must have triggered retries")
    }

    @Test
    fun speedUpVsSingleNode_underSimulatedBandwidth() = runTest {
        val net = FakeNetwork.Config(latencyMeanMs = 20, latencyJitterMs = 5, bytesPerSecond = 2_000_000)

        val t0 = currentTime
        newJob().runLocally(SimulatedCostExecutor(costMs, inner))
        val singleMs = currentTime - t0

        val m = mesh(workerCount = 3, net = net)
        advanceTimeBy(500) // let workers join, so we time the job and not discovery
        val t1 = currentTime
        assertEquals(expected(), m.coordinator.runJob(newJob()))
        val meshMs = currentTime - t1

        val speedUp = singleMs.toDouble() / meshMs
        println("BENCH spike=mesh env=fake metric=single_node_ms value=$singleMs tiles=$tiles cost_ms=$costMs")
        println("BENCH spike=mesh env=fake metric=mesh_ms value=$meshMs workers=3 bw_Bps=2000000 tile_kb=64")
        println("BENCH spike=mesh env=fake metric=speedup_x100 value=${(speedUp * 100).toInt()} workers=3")
        assertTrue(speedUp > 2.0, "3 workers should beat one node clearly; got $speedUp")
    }

    @Test
    fun pingMeasuresRoundTripAndTimesOutOnDeadNode() = runTest {
        val m = mesh(workerCount = 1, net = FakeNetwork.Config(latencyMeanMs = 20, latencyJitterMs = 0))
        advanceTimeBy(500)
        assertEquals(40L, m.coordinator.ping(NodeId("W1")))
        m.net.kill(NodeId("W1"))
        assertEquals(null, m.coordinator.ping(NodeId("W1"), timeoutMs = 1_000))
    }

    @Test
    fun workerRejoinsAfterBeingDisconnected_andTakesWorkAgain() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config())
        val cT = net.node("C")
        val c = Coordinator(cT, backgroundScope, goodKey, MeshConfig(), clock, "fake")
        val w = Worker(net.node("W1"), backgroundScope, goodKey, ::caps, SimulatedCostExecutor(costMs, inner))
        c.start(); w.start()
        advanceTimeBy(500)
        assertEquals(NodeId("C"), w.connectedTo)

        cT.disconnect(NodeId("W1")) // like Nearby's onDisconnected on the worker side
        advanceTimeBy(100)
        assertEquals(null, w.connectedTo)

        advanceTimeBy(2_000) // back-off + rediscovery + reconnect + Hello
        assertEquals(NodeId("C"), w.connectedTo, "worker should rejoin on its own")
        assertEquals(expected(), c.runJob(newJob()))
        assertEquals(tiles, w.tasksExecuted)
    }

    @Test
    fun nodeWithWrongPairingCode_isRejectedAndGetsNoWork() = runTest {
        val m = mesh(workerCount = 2, net = FakeNetwork.Config(), rogueKey = MeshSecret("000000"))
        val result = m.coordinator.runJob(newJob())

        assertEquals(expected(), result)
        assertTrue(m.coordinator.events.any { it is CoordinatorEvent.Rejected && it.peer == NodeId("ROGUE") })
        assertTrue(NodeId("ROGUE") !in m.coordinator.aliveWorkers)
        assertEquals(0, m.workers.getValue(NodeId("ROGUE")).tasksExecuted)
    }

    @Test
    fun killedWorkerThatComesBack_isDeclaredDeadThenRejoinsAndWorks() = runTest {
        // Simulator mode's "kill" / "revive" buttons: airplane mode on, wait for DEAD, airplane mode off.
        val m = mesh(workerCount = 2, net = FakeNetwork.Config())
        advanceTimeBy(1_000)
        m.net.kill(NodeId("W2"))
        advanceTimeBy(7_000)
        assertEquals(NodeStatus.DEAD, m.coordinator.status(NodeId("W2")))
        m.net.revive(NodeId("W2"))
        advanceTimeBy(3_000)
        assertEquals(NodeStatus.ALIVE, m.coordinator.status(NodeId("W2")))
        assertEquals(expected(), m.coordinator.runJob(newJob()))
        assertTrue(m.workers.getValue(NodeId("W2")).tasksExecuted > 0)
    }

    @Test
    fun slowedExecutorTakesFactorTimesLonger_withTheSameResult() = runTest {
        val clock = { testScheduler.currentTime }
        val base = SimulatedCostExecutor(100, inner)
        val slow = dev.snh26.mesh.job.SlowedExecutor(4.0, clock, base)
        val input = ByteArray(64) { it.toByte() }
        val t0 = currentTime
        val out = slow.execute(input)
        assertEquals(400, currentTime - t0)
        assertTrue(out.contentEquals(base.execute(input)))
    }
}
