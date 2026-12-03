package dev.snh26.mesh

import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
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
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Feature #9: trust controls. Owners decide when their phone helps; the coordinator can remove a phone. env=fake. */
class TrustTest {
    private val secret = MeshSecret("482913")

    @Test
    fun pauseRules_userSwitch_chargingOnly_batteryFloor_heat() {
        val p = TrustPolicy(batteryFloorPct = 20)
        assertNull(p.pauseReason(batteryPct = 50, charging = false))
        assertEquals("battery 18% is below its 20% floor", p.pauseReason(18, charging = false))
        assertNull(p.pauseReason(18, charging = true), "charging: the floor doesn't apply")
        assertEquals("only shares while charging", p.copy(chargingOnly = true).pauseReason(90, charging = false))
        assertEquals("paused by its owner", p.copy(pausedByUser = true).pauseReason(90, charging = true))
        assertEquals("too hot, cooling down", p.pauseReason(90, false, thermal = TrustPolicy.THERMAL_SEVERE))
        assertEquals(50, p.effectiveCapPct(thermal = TrustPolicy.THERMAL_MODERATE), "warm: capped at 50 %")
        assertEquals(30, p.copy(cpuCapPct = 30).effectiveCapPct(thermal = TrustPolicy.THERMAL_MODERATE))
        assertEquals(100, p.effectiveCapPct())
    }

    private class Mesh(val c: Coordinator, val nodes: Map<String, MeshNode>, val ran: MutableMap<String, Int>, val logs: Map<String, ActivityLog>)

    /** C coordinates; A and B compute "work" (200 ms). [paused]/[cap] are read live, like the app's settings. */
    private fun TestScope.mesh(paused: MutableMap<String, String?>, cap: MutableMap<String, Int> = mutableMapOf()): Mesh {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 20, latencyJitterMs = 0))
        val c = Coordinator(net.node("C"), backgroundScope, secret, MeshConfig(speculation = false), clock, "fake")
        c.start()
        val ran = mutableMapOf<String, Int>()
        val logs = mutableMapOf<String, ActivityLog>()
        val nodes = listOf("A", "B").associateWith { name ->
            val log = ActivityLog(clock).also { logs[name] = it }
            val work = DutyCycleExecutor({ cap[name] ?: 100 }, clock, TaskExecutor { input ->
                ran[name] = (ran[name] ?: 0) + 1
                delay(200)
                input
            })
            MeshNode(net.node(name), backgroundScope, secret,
                { Capabilities(4, 4096, false, false, 80, false, "fake", listOf("work"), paused = paused[name]) },
                log.watch(mapOf("work" to work)), MeshConfig(speculation = false), clock).also { it.startWorker() }
        }
        return Mesh(c, nodes, ran, logs)
    }

    private fun inputs(n: Int) = List(n) { byteArrayOf(it.toByte()) }

    @Test
    fun aPausedPhoneGetsNoWork_andWhyThisPhoneSaysSo_untilItResumes() = runTest {
        val paused = mutableMapOf<String, String?>("B" to "battery 12% is below its 15% floor")
        val m = mesh(paused)
        advanceTimeBy(2_000)
        val done = mutableListOf<StageDone>()
        val job = async { m.c.runPipeline("j", listOf(Stage("work")), inputs(10), onStage = { done += it }) }
        advanceTimeBy(20_000)
        job.await()
        assertEquals(null, m.ran["B"], "B was paused: no tasks")
        assertEquals("paused: battery 12% is below its 15% floor", done.first().why!!.options.single { it.phone == "B" }.note)

        paused["B"] = null // resumes: next heartbeat, B is back in the schedule
        advanceTimeBy(2_000)
        assertTrue(m.c.events.any { it is CoordinatorEvent.Paused && it.name == "B" && it.reason == null }, "the resume is on the timeline")
        val job2 = async { m.c.runPipeline("k", listOf(Stage("work")), inputs(10)) }
        advanceTimeBy(20_000)
        job2.await()
        assertTrue((m.ran["B"] ?: 0) > 0)
    }

    @Test
    fun aCpuCap_makesThePhoneRest_soTheSchedulerGivesItLessWork() = runTest {
        val m = mesh(mutableMapOf(), cap = mutableMapOf("B" to 25)) // B rests 3x as long as it works
        advanceTimeBy(2_000)
        val job = async { m.c.runPipeline("j", listOf(Stage("work")), inputs(40)) }
        advanceTimeBy(60_000)
        job.await()
        val a = m.ran.getValue("A")
        val b = m.ran.getValue("B")
        println("BENCH spike=trust env=fake metric=cpu_cap_share value=$b cap_pct=25 a=$a b=$b")
        assertTrue(b * 2 < a, "capped B did much less: A=$a B=$b")
        // Its reported time includes the rest, so the scheduler learned it as ~4x slower (800 vs 200 ms).
        val bInfo = m.c.snapshot().single { it.name == "B" }
        assertTrue(bInfo.avgTaskMs!! in 600L..1000L, "B's learned time ${bInfo.avgTaskMs}")
    }

    @Test
    fun whatRanOnMyPhone_logsEveryTask_withOutcome_andWhatIsRunningNow() = runTest {
        val clock = { testScheduler.currentTime }
        val log = ActivityLog(clock)
        val ex = log.watch(mapOf(
            "listen" to TaskExecutor { delay(500); it },
            "bad" to TaskExecutor { throw IllegalStateException("boom") },
        ))
        val run = async { ex.getValue("listen").execute(ByteArray(1)) }
        advanceTimeBy(100)
        assertEquals(setOf("listen"), log.running(), "e.g. 'the mesh is using your microphone'")
        run.await()
        assertTrue(log.running().isEmpty())
        assertFailsWith<IllegalStateException> { ex.getValue("bad").execute(ByteArray(1)) }
        val e = log.entries()
        assertEquals(listOf("listen" to true, "bad" to false), e.map { it.kind to it.ok })
        assertEquals(500L, e[0].ms)
        assertEquals("boom", e[1].error)
    }

    @Test
    fun aRemovedPhone_losesItsTasks_cantRejoin_evenAfterAFailover() = runTest {
        val m = mesh(mutableMapOf())
        advanceTimeBy(2_000)
        val job = async { m.c.runPipeline("j", listOf(Stage("work")), inputs(20)) }
        advanceTimeBy(500)
        val bId = m.c.snapshot().single { it.name == "B" }.id
        m.c.ban(bId)
        advanceTimeBy(30_000)
        assertEquals(20, job.await().size, "B's tasks moved to A")
        assertTrue(m.c.snapshot().none { it.name == "B" })
        assertEquals(Worker.State.DENIED, m.nodes.getValue("B").worker!!.state)
        assertTrue(m.c.events.any { it is CoordinatorEvent.Banned && it.name == "B" })
        assertEquals(setOf("B"), m.c.bannedNames)

        // The ban is in the roster: if A takes over, it keeps B out too.
        val roster = assertNotNull(m.nodes.getValue("A").worker!!.roster)
        assertEquals(listOf("B"), roster.banned)
    }

    @Test
    fun aBannedName_isTurnedAwayByANewCoordinator() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        val c = Coordinator(net.node("C2"), backgroundScope, secret, MeshConfig(), clock, "fake", preBanned = setOf("B"))
        c.start()
        val b = MeshNode(net.node("B"), backgroundScope, secret,
            { Capabilities(4, 4096, false, false, 80, false, "fake", listOf("work")) }, emptyMap(), MeshConfig(), clock)
        b.startWorker()
        advanceTimeBy(5_000)
        assertEquals(Worker.State.DENIED, b.worker!!.state)
        assertTrue(c.snapshot().none { it.name == "B" })
        assertTrue(c.events.any { it is CoordinatorEvent.Rejected && it.peer == NodeId("B") })
    }
}
