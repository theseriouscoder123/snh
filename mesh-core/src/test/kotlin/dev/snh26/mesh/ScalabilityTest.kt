package dev.snh26.mesh

import dev.snh26.mesh.job.HashTileExecutor
import dev.snh26.mesh.job.SimulatedCostExecutor
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 5: how does the mesh scale from 1 to 16 phones? SIMULATED ONLY (env=fake): FakeNetwork in virtual time.
 *
 * Links match simulator mode (60 ± 30 ms latency, 700 kB/s per radio, in the range the spike measured on real phones).
 * Nearby's P2P_STAR means every task input leaves through the coordinator's ONE radio, which is what limits scaling.
 * The coordinator computes too. "Alone" = one phone doing every task, no network.
 *
 * Three workloads, same total compute per task count, different bytes per unit of compute:
 *  - compute-heavy: 4 KB in, 400 ms compute (like a fractal tile / hash tile)
 *  - balanced:     32 KB in, 200 ms compute
 *  - data-heavy:   64 KB in, 100 ms compute (like shipping a photo for a quick ML pass)
 *
 * Writes mesh-core/build/scalability.csv; `python tools/scalability_chart.py` turns it into docs/img/scalability.svg.
 */
class ScalabilityTest {
    private val secret = MeshSecret("482913")
    private val inner = HashTileExecutor(rounds = 5)
    private val net = FakeNetwork.Config(latencyMeanMs = 60, latencyJitterMs = 30, bytesPerSecond = 700_000)
    private val tasks = 96
    private val phoneCounts = listOf(1, 2, 4, 6, 8, 10, 12, 14, 16)

    private class Workload(val name: String, val inputKb: Int, val costMs: Long)

    private val workloads = listOf(
        Workload("compute-heavy", 4, 400),
        Workload("balanced", 32, 200),
        Workload("data-heavy", 64, 100),
    )

    private fun caps() = Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "fake")
    private fun job(w: Workload) = TileJob("scale", Random(5).nextBytes(tasks * w.inputKb * 1024), tasks)

    /** Runs one job on [phones] phones (coordinator + phones-1 workers) in its own scope; returns (ms, coordinator). */
    private suspend fun TestScope.timeMesh(w: Workload, phones: Int, kill: Int = 0): Pair<Long, Coordinator> {
        val runScope = CoroutineScope(backgroundScope.coroutineContext + Job())
        try {
            val clock = { testScheduler.currentTime }
            val network = FakeNetwork(runScope, clock, net, seed = phones.toLong())
            val local = LocalCompute(caps(), SimulatedCostExecutor(w.costMs, inner))
            val c = Coordinator(network.node("C"), runScope, secret, MeshConfig(), clock, "fake", local = local)
            val workers = (1 until phones).map { i ->
                Worker(network.node("W$i"), runScope, secret, ::caps, SimulatedCostExecutor(w.costMs, inner), clock = clock)
            }
            c.start(); workers.forEach { it.start() }
            advanceTimeBy(2_000) // everyone joined: we time the job, not discovery
            val t0 = currentTime
            val result = runScope.async { c.runJob(job(w)) }
            if (kill > 0) {
                advanceTimeBy(2_000)
                (1..kill).forEach { network.kill(NodeId("W$it")) } // silent, like airplane mode
            }
            assertEquals(job(w).runLocally(inner), result.await(), "wrong result: ${w.name} phones=$phones kill=$kill")
            return (currentTime - t0) to c
        } finally {
            runScope.cancel()
        }
    }

    @Test
    fun sweep1To16Phones_threeWorkloads() = runTest {
        val rows = mutableListOf("workload,phones,ms,alone_ms,speedup,efficiency")
        val speedups = mutableMapOf<String, Map<Int, Double>>()
        for (w in workloads) {
            val alone = tasks * w.costMs
            val s = mutableMapOf<Int, Double>()
            for (n in phoneCounts) {
                val ms = if (n == 1) alone else timeMesh(w, n).first
                val speedup = alone.toDouble() / ms
                s[n] = speedup
                rows += "${w.name},$n,$ms,$alone,${"%.2f".format(speedup)},${"%.2f".format(speedup / n)}"
                println("BENCH spike=mesh env=fake metric=scale_ms value=$ms phones=$n workload=${w.name} speedup_x100=${(speedup * 100).toInt()}")
            }
            speedups[w.name] = s
        }
        File("build").mkdirs()
        File("build/scalability.csv").writeText(rows.joinToString("\n") + "\n")

        val compute = speedups.getValue("compute-heavy")
        val data = speedups.getValue("data-heavy")
        // Compute-heavy work keeps scaling: more phones never makes it meaningfully slower, and 16 phones beat 8.
        phoneCounts.zipWithNext().forEach { (a, b) -> assertTrue(compute.getValue(b) >= compute.getValue(a) * 0.95, "compute $a->$b") }
        assertTrue(compute.getValue(16) > compute.getValue(8))
        assertTrue(compute.getValue(16) > 6.0, "16 phones, compute-heavy: ${compute[16]}")
        // Data-heavy work hits the coordinator's radio: it scales far worse than compute-heavy work.
        assertTrue(data.getValue(16) < compute.getValue(16) / 2, "data-heavy should be radio-bound: ${data[16]} vs ${compute[16]}")
    }

    @Test
    fun eightPhones_twoDieMidJob_stillCorrect_andCostIsBounded() = runTest {
        val w = workloads.first()
        val (healthy, _) = timeMesh(w, 8)
        val (faulty, c) = timeMesh(w, 8, kill = 2)
        val dead = c.events.filterIsInstance<CoordinatorEvent.NodeDead>()
        println("BENCH spike=mesh env=fake metric=scale_kill_ms value=$faulty phones=8 killed=2 healthy_ms=$healthy")
        File("build").mkdirs()
        File("build/scalability_failure.csv").writeText("phones,killed,healthy_ms,faulty_ms\n8,2,$healthy,$faulty\n")
        assertTrue(faulty > healthy, "losing 2 of 8 phones must cost something")
        // Losing 25% of phones (and ~5 s to notice) should cost well under 2x the healthy time.
        assertTrue(faulty < healthy * 2, "faulty=$faulty healthy=$healthy")
        assertTrue(dead.size <= 2)
    }
}
