package dev.snh26.mesh

import dev.snh26.mesh.job.HashTileExecutor
import dev.snh26.mesh.job.SimulatedCostExecutor
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.FrameCodec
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
 * Phase 1: make the mesh actually faster than its fastest phone.
 * Speeds mirror the spike: fast phone ≈ 2 s/tile (Pixel 8), slow phone ≈ 4× slower (A31). Scaled down 5× here
 * (400 ms vs 1600 ms) so tests stay quick; ratios are what matter. Bandwidth 500 kB/s ≈ the measured real links.
 * All numbers printed are env=fake (simulated).
 */
class SchedulingTest {
    private val key = FrameCodec.keyFromPairingCode("482913")
    private val inner = HashTileExecutor(rounds = 50)
    private val tiles = 24
    private val fast = 400L
    private val slow = 1_600L
    private val realisticNet = FakeNetwork.Config(latencyMeanMs = 50, latencyJitterMs = 20, bytesPerSecond = 500_000)

    private fun caps() = Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "wifi")
    private fun newJob() = TileJob("job1", Random(1).nextBytes(tiles * 64 * 1024), tiles)
    private suspend fun expected() = newJob().runLocally(inner)

    private class Run(val net: FakeNetwork, val c: Coordinator, val workers: Map<NodeId, Worker>)

    private fun TestScope.mesh(workerCosts: List<Long>, localCost: Long?, config: MeshConfig = MeshConfig()): Run {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, realisticNet, seed = 11)
        val local = localCost?.let { LocalCompute(caps(), SimulatedCostExecutor(it, inner)) }
        val c = Coordinator(net.node("C"), backgroundScope, FrameCodec(key), config, clock, "fake", local = local)
        val ws = workerCosts.withIndex().associate { (i, cost) ->
            val t = net.node("W${i + 1}")
            t.localId to Worker(t, backgroundScope, FrameCodec(key), ::caps, SimulatedCostExecutor(cost, inner), config, clock = clock)
        }
        c.start()
        ws.values.forEach { it.start() }
        return Run(net, c, ws)
    }

    private suspend fun TestScope.timeJob(r: Run): Long {
        advanceTimeBy(1_000) // let workers join
        val t0 = currentTime
        assertEquals(expected(), r.c.runJob(newJob()))
        return currentTime - t0
    }

    private val fastestAloneMs = 24 * 400L // one fast phone, no network

    @Test
    fun spikeSetup_fastPlusSlowWorker_nowBeatsFastestPhoneAlone() = runTest {
        // The exact spike topology: coordinator does NOT compute, workers are fast + 4x slower.
        // In the spike this was 7.6 % SLOWER than the fast phone alone.
        val ms = timeJob(mesh(listOf(fast, slow), localCost = null))
        println("BENCH spike=mesh env=fake metric=fast_plus_slow_ms value=$ms alone_ms=$fastestAloneMs coordinator_computes=false")
        assertTrue(ms < fastestAloneMs, "mesh $ms ms should beat fastest-alone $fastestAloneMs ms")
    }

    @Test
    fun coordinatorComputesToo_threePhonesClearlyFaster() = runTest {
        // Real target topology: coordinator (fast) + fast worker + slow worker. Ideal capacity = 1 + 1 + 0.25 = 2.25x.
        val r = mesh(listOf(fast, slow), localCost = fast)
        val ms = timeJob(r)
        val speedUp = fastestAloneMs.toDouble() / ms
        println("BENCH spike=mesh env=fake metric=three_phone_ms value=$ms alone_ms=$fastestAloneMs speedup_x100=${(speedUp * 100).toInt()}")
        assertTrue(speedUp > 1.7, "expected > 1.7x of an ideal 2.25x, got $speedUp")
        assertTrue((r.c.tasksCompletedBy()[NodeId("C")] ?: 0) > 0, "coordinator should have done tiles itself")
    }

    @Test
    fun slowPhoneGetsProportionallyFewerTasks() = runTest {
        val r = mesh(listOf(fast, slow), localCost = null)
        timeJob(r)
        val byNode = r.c.tasksCompletedBy()
        val fastDone = byNode[NodeId("W1")] ?: 0
        val slowDone = byNode[NodeId("W2")] ?: 0
        assertTrue(fastDone >= 3 * slowDone, "fast=$fastDone slow=$slowDone: a 4x slower phone should get far fewer tiles")
        val learned = r.c.snapshot().associate { it.id to it.avgTaskMs }
        assertEquals(fast, learned[NodeId("W1")], "learned speed of the fast phone")
    }

    @Test
    fun speculationOn_isNoSlowerThanOff() = runTest {
        // What tail re-execution buys: same topology and seed, run one after the other on separate fake networks.
        val off = timeJob(mesh(listOf(fast, slow), localCost = null, MeshConfig(speculation = false)))
        val on = timeJob(mesh(listOf(fast, slow), localCost = null))
        println("BENCH spike=mesh env=fake metric=tail_ms value=$on speculation=on")
        println("BENCH spike=mesh env=fake metric=tail_ms value=$off speculation=off")
        assertTrue(on <= off, "speculation on=$on ms should not be slower than off=$off ms")
    }

    @Test
    fun stalledPhone_itsTasksAreCopiedBeforeItIsDeclaredDead() = runTest {
        // A phone that stalls for 4 s (SUSPECT, never DEAD, like the Pixel in Block 3) shouldn't freeze the job tail.
        val r = mesh(listOf(fast, fast), localCost = null)
        val job = async { r.c.runJob(newJob()) }
        advanceTimeBy(1_000 + 24 / 2 * fast - 1_000) // near the end of the job
        r.net.partition(setOf(NodeId("C"), NodeId("W1")), setOf(NodeId("W2")))
        advanceTimeBy(4_000)
        r.net.heal()
        assertEquals(expected(), job.await())
        assertTrue(r.c.events.none { it is CoordinatorEvent.NodeDead }, "a 4 s stall must not be declared dead")
        assertTrue(
            r.c.events.any { it is CoordinatorEvent.TaskSpeculated && it.original == NodeId("W2") },
            "the stalled phone's tasks should have been copied to the healthy one",
        )
    }

    @Test
    fun duplicateCopyIsCancelledOrIgnored_resultStillCorrect() = runTest {
        val r = mesh(listOf(fast, slow), localCost = null)
        timeJob(r)
        val speculated = r.c.events.count { it is CoordinatorEvent.TaskSpeculated }
        val skipped = r.workers.values.sumOf { it.tasksSkipped }
        val duplicates = r.c.events.count { it is CoordinatorEvent.DuplicateResult }
        println("BENCH spike=mesh env=fake metric=speculated value=$speculated skipped=$skipped duplicates=$duplicates")
        assertTrue(speculated > 0, "the slow phone's last tile should have been copied")
    }
}
