package dev.snh26.mesh

import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.sync.ClockSync
import dev.snh26.mesh.sync.Metronome
import dev.snh26.mesh.sync.PlayPlan
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synced speakers: one clock for the group, and where each player should be. env=fake (virtual time). */
class SpeakerTest {
    @Test
    fun clockSync_keepsTheSampleWithTheShortestRoundTrip() {
        val s = ClockSync()
        // True offset +1000. A slow, lopsided exchange (90 ms out, 10 back) and a quick one (5 and 5).
        s.add(t0 = 0, t1 = 1_090, t2 = 100)
        s.add(t0 = 200, t1 = 1_205, t2 = 210)
        assertEquals(10, s.best!!.rttMs)
        assertEquals(1_000, s.best!!.offsetMs)
        assertEquals(1_500, s.toCoordinator(500))
        assertEquals(500, s.toLocal(1_500))
        assertNull(ClockSync().toCoordinator(0), "no estimate before the first answer")
    }

    @Test
    fun everyPhoneLearnsTheCoordinatorsClock_includingOneTwoHopsAway() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        // Each phone's own steady clock is far from the others' (phones boot at different times).
        val skew = mapOf("K" to 0L, "B" to -73_000L, "F" to 412_345L)
        fun phone(name: String) = MeshNode(
            net.node(name), backgroundScope, MeshSecret("482913"),
            { Capabilities(4, 4096, false, false, 80, false, "fake", listOf(TaskKinds.HASH)) },
            emptyMap(), MeshConfig(extendedRange = true), clock, "fake",
            wallClock = { 0L }, syncClock = { clock() + skew.getValue(name) },
        )
        val k = phone("K").apply { startCoordinator() }
        val b = phone("B").apply { startWorker() }
        net.outOfRange("K", "F")
        val f = phone("F").apply { startWorker() }
        advanceTimeBy(20_000)
        for ((p, name) in listOf(b to "B", f to "F")) {
            val est = assertNotNull(p.speakerClock.sync.best, "$name has an estimate")
            val truth = -skew.getValue(name) // coordinator time - this phone's time
            val err = abs(est.offsetMs - truth)
            assertTrue(err <= est.errorBoundMs, "$name: off by $err ms, within its bound of ${est.errorBoundMs} ms")
            assertTrue(err <= 25, "$name: off by $err ms with 40±10 ms links")
            assertEquals(k.coordinatorTime(), p.coordinatorTime()!! - (est.offsetMs - truth), "$name reads the coordinator's clock")
        }
        assertEquals(k.localTime(), k.coordinatorTime(), "the coordinator is the reference")
    }

    @Test
    fun aPlayPlanSaysWhereThePlayerShouldBe() {
        val plan = PlayPlan("t", startAtMs = 10_000, fromMs = 2_000, durationMs = 30_000, loop = false)
        assertNull(plan.positionAt(9_999), "not started")
        assertEquals(2_000, plan.positionAt(10_000))
        assertEquals(7_000, plan.positionAt(15_000))
        assertNull(plan.positionAt(38_000), "ended")
        val looped = plan.copy(loop = true)
        assertEquals(1_000, looped.positionAt(39_000), "wraps round when it loops")
        assertEquals(plan, PlayPlan.from(plan.meta()), "travels as packet metadata")
        // Player error near the loop point: 29 990 vs 10 is 20 ms early, not 29 980 ms late.
        assertEquals(-20, PlayPlan.error(29_990, 10, 30_000, loop = true))
        assertEquals(35, PlayPlan.error(5_035, 5_000, 30_000, loop = false))
    }

    @Test
    fun theMetronomeClicksOnEveryBeat() {
        val wav = Metronome.wav(bpm = 120, seconds = 4, sampleRate = 8_000)
        assertEquals("RIFF", wav.copyOfRange(0, 4).decodeToString())
        assertEquals(4_000, Metronome.durationMs(wav))
        assertEquals((0 until 8).map { it * 4_000 + 1 }, Metronome.clickStarts(wav), "a click every 500 ms")
    }

    @Test
    fun aSmallGapIsClosedBySpeed_notByJumping() {
        assertEquals(1f, PlayPlan.speedFor(8), "in step: normal speed")
        assertTrue(PlayPlan.speedFor(200) < 1f, "ahead: a little slower")
        assertTrue(PlayPlan.speedFor(-200) > 1f, "behind: a little faster")
        assertEquals(1f - PlayPlan.MAX_NUDGE, PlayPlan.speedFor(5_000), "never more than the limit")
        assertEquals(0.95f, PlayPlan.speedFor(200), 0.001f, "200 ms ahead closes in about 4 s")
    }
}
