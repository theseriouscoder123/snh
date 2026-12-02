package dev.snh26.mesh

import dev.snh26.mesh.job.HashTileExecutor
import dev.snh26.mesh.job.SimulatedCostExecutor
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.Frame
import dev.snh26.mesh.protocol.FrameCodec
import dev.snh26.mesh.protocol.TaskAssign
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.security.ReplayWindow
import dev.snh26.mesh.security.Role
import dev.snh26.mesh.security.SecureLink
import dev.snh26.mesh.security.Wire
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Phase 3: one test (at least) per security / privacy / robustness property. Network tests run on the FakeNetwork
 * in virtual time; the attacker is modelled with FakeNetwork.tap (eavesdrop) and FakeNetwork.inject (replay/forge).
 */
class SecurityTest {
    private val code = "482913"
    private val inner = HashTileExecutor(rounds = 50)
    private fun caps() = Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "wifi")

    // ---------------- Crypto building blocks ----------------

    private fun linkPair(workerCode: String = code, salt: ByteArray = MeshSecret.randomBytes(16)): Pair<SecureLink, SecureLink> {
        val nc = MeshSecret.randomBytes(16)
        val nw = MeshSecret.randomBytes(16)
        return SecureLink(MeshSecret(code).sessionKey(salt), nc, nw, Role.COORDINATOR) to
            SecureLink(MeshSecret(workerCode).sessionKey(salt), nc, nw, Role.WORKER)
    }

    @Test
    fun frameCodecRoundTripsAndRejectsGarbage() {
        val payload = ByteArray(1000) { it.toByte() }
        val back = FrameCodec.decode(FrameCodec.encode(Frame(TaskAssign("j", 3, 1), payload)))
        assertEquals(TaskAssign("j", 3, 1), back.message)
        assertContentEquals(payload, back.payload)
        assertFailsWith<SecurityException> { FrameCodec.decode(ByteArray(3)) }
        assertFailsWith<SecurityException> { FrameCodec.decode(byteArrayOf(0, 0, 0, 2, '{'.code.toByte(), 'x'.code.toByte())) }
    }

    @Test
    fun sameCodeDifferentSessionSalt_givesDifferentKeys() {
        val a = MeshSecret(code).sessionKey(MeshSecret.randomBytes(16))
        val b = MeshSecret(code).sessionKey(MeshSecret.randomBytes(16))
        assertFalse(a.contentEquals(b), "a new session must never reuse the previous session's key")
    }

    @Test
    fun linkRoundTripsBothWays_andBothSidesShowTheSameVerifyCode() {
        val (c, w) = linkPair()
        assertContentEquals("to worker".encodeToByteArray(), w.open(c.seal("to worker".encodeToByteArray())))
        assertContentEquals("to coordinator".encodeToByteArray(), c.open(w.seal("to coordinator".encodeToByteArray())))
        assertEquals(c.verifyCode, w.verifyCode)
        assertTrue(Regex("\\d{4}").matches(c.verifyCode))
    }

    @Test
    fun confidentiality_ciphertextDoesNotContainThePlaintext() {
        val (c, _) = linkPair()
        val secret = "RELIEF CAMP WATER HERE".repeat(20).encodeToByteArray()
        assertFalse(contains(c.seal(secret), "RELIEF CAMP".encodeToByteArray()))
    }

    @Test
    fun integrity_anyFlippedByteIsRejected() {
        val (c, w) = linkPair()
        val sealed = c.seal(ByteArray(64) { it.toByte() })
        for (i in sealed.indices) { // header (direction, sequence), ciphertext and tag
            val bad = sealed.copyOf().also { it[i] = (it[i] + 1).toByte() }
            assertFailsWith<SecurityException>("byte $i") { w.open(bad) }
        }
        assertContentEquals(ByteArray(64) { it.toByte() }, w.open(sealed)) // the untouched one still opens
    }

    @Test
    fun wrongPairingCode_cannotOpenFrames() {
        val (c, w) = linkPair(workerCode = "111111")
        assertFailsWith<SecurityException> { w.open(c.seal("hello".encodeToByteArray())) }
    }

    @Test
    fun replayIsRejected_butModestReorderingIsAccepted() {
        val (c, w) = linkPair()
        val f = (0 until 3).map { c.seal(byteArrayOf(it.toByte())) }
        w.open(f[2]); w.open(f[0]); w.open(f[1]) // out of order is fine
        assertFailsWith<SecurityException> { w.open(f[0]) }
        assertFailsWith<SecurityException> { w.open(f[2]) }
    }

    @Test
    fun reflectedFrameIsRejected() {
        val (c, _) = linkPair()
        // An attacker bounces the coordinator's own frame back at it, pretending the worker sent it.
        assertFailsWith<SecurityException> { c.open(c.seal("assign".encodeToByteArray())) }
    }

    @Test
    fun frameFromAnotherLinkOrAnotherSession_isRejected() {
        val salt = MeshSecret.randomBytes(16)
        val (c1, _) = linkPair(salt = salt)
        val (_, w2) = linkPair(salt = salt) // same session, different phone (different nonces)
        assertFailsWith<SecurityException> { w2.open(c1.seal("x".encodeToByteArray())) }
        val (_, wOld) = linkPair() // a different session altogether
        assertFailsWith<SecurityException> { wOld.open(c1.seal("x".encodeToByteArray())) }
    }

    @Test
    fun replayWindowForgetsNothingInside64_andRefusesOlder() {
        val r = ReplayWindow()
        assertTrue(r.accept(100))
        assertTrue(r.accept(40)) // 60 back: inside the window
        assertFalse(r.accept(40))
        assertFalse(r.accept(30)) // 70 back: too old to tell, so refused
        assertTrue(r.accept(1_000))
        assertFalse(r.accept(100))
        assertFalse(r.accept(-1))
    }

    // ---------------- On the (fake) air ----------------

    private class Setup(val net: FakeNetwork, val c: Coordinator, val cT: FakeNetwork.FakeTransport, val workers: List<Worker>)

    private fun TestScope.setup(
        workers: Int,
        config: MeshConfig = MeshConfig(),
        workerCodes: List<String> = List(workers) { code },
        costMs: Long = 400,
    ): Setup {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(), seed = 3)
        val cT = net.node("C")
        val c = Coordinator(cT, backgroundScope, MeshSecret(code), config, clock, "fake")
        val ws = workerCodes.mapIndexed { i, wc ->
            Worker(net.node("W${i + 1}"), backgroundScope, MeshSecret(wc), ::caps, SimulatedCostExecutor(costMs, inner), config, clock = clock)
        }
        c.start(); ws.forEach { it.start() }
        return Setup(net, c, cT, ws)
    }

    private fun job(marker: String = "x", tiles: Int = 8) =
        TileJob("job1", marker.encodeToByteArray().let { m -> ByteArray(tiles * 4096) { m[it % m.size] } }, tiles)

    @Test
    fun eavesdropperSeesNoTaskDataAndNoCapabilities() = runTest {
        val s = setup(workers = 2)
        val onAir = mutableListOf<ByteArray>()
        s.net.tap = { _, _, b -> onAir += b }
        val j = job(marker = "PRIVATE-PHOTO-BYTES-")
        assertEquals(j.runLocally(inner), s.c.runJob(j))

        assertTrue(onAir.size > 20)
        assertTrue(onAir.none { contains(it, "PRIVATE-PHOTO".encodeToByteArray()) }, "task inputs must be encrypted")
        assertTrue(onAir.none { contains(it, "cpuCores".encodeToByteArray()) }, "heartbeats/capabilities must be encrypted")
        // Only the handshake travels in the clear (OFFER, JOIN header); everything else is DATA.
        assertTrue(onAir.all { it[0] == Wire.OFFER || it[0] == Wire.JOIN || it[0] == Wire.DATA })
    }

    @Test
    fun capturedFramesReplayedOrReflected_areRejectedAndChangeNothing() = runTest {
        val s = setup(workers = 1)
        val fromWorker = mutableListOf<ByteArray>()
        val toWorker = mutableListOf<ByteArray>()
        s.net.tap = { from, _, b ->
            if (b[0] == Wire.DATA) (if (from == NodeId("W1")) fromWorker else toWorker) += b
        }
        val j = job()
        s.c.runJob(j)
        s.net.tap = null
        val executed = s.workers[0].tasksExecuted
        val eventsBefore = s.c.events.size

        // Replay every frame the worker ever sent (heartbeats, results) back to the coordinator.
        fromWorker.forEach { s.net.inject(NodeId("W1"), NodeId("C"), it) }
        // Replay every frame the coordinator sent (task assignments) to the worker: it must not compute again.
        toWorker.forEach { s.net.inject(NodeId("C"), NodeId("W1"), it) }
        // Reflect coordinator frames back at the coordinator as if from the worker.
        toWorker.take(3).forEach { s.net.inject(NodeId("W1"), NodeId("C"), it) }
        advanceTimeBy(2_000)

        val rejected = s.c.events.drop(eventsBefore).filterIsInstance<CoordinatorEvent.Rejected>()
        assertTrue(rejected.count { "replayed" in it.reason } >= fromWorker.size - 2, "replays: ${rejected.map { it.reason }.toSet()}")
        assertTrue(rejected.any { "direction" in it.reason }, "reflection must be caught")
        assertTrue(s.c.events.drop(eventsBefore).none { it is CoordinatorEvent.DuplicateResult })
        assertEquals(executed, s.workers[0].tasksExecuted, "replayed assignments must not run")
    }

    @Test
    fun wrongPairingCode_isToldOnce_andStopsTrying() = runTest {
        val s = setup(workers = 2, workerCodes = listOf(code, "000000"))
        advanceTimeBy(15_000)
        val rogue = s.workers[1]
        assertEquals(Worker.State.DENIED, rogue.state)
        assertEquals("wrong pairing code", rogue.lastError)
        assertEquals(1, s.c.events.count { it is CoordinatorEvent.Rejected && it.peer == NodeId("W2") }, "no retry storm")
        assertEquals(listOf(NodeId("W1")), s.c.aliveWorkers)
    }

    @Test
    fun withApproval_joinersWaitUntilApproved_denyStopsThem() = runTest {
        val s = setup(workers = 2, config = MeshConfig(requireApproval = true))
        advanceTimeBy(1_000)
        assertEquals(emptyList(), s.c.aliveWorkers, "nobody gets work before approval")
        val pending = s.c.pendingJoins().associateBy { it.id }
        assertEquals(setOf(NodeId("W1"), NodeId("W2")), pending.keys)
        // Both screens show the same 4 digits for the same phone, and different phones get different codes (usually).
        assertEquals(s.workers[0].verifyCode, pending.getValue(NodeId("W1")).verifyCode)
        assertEquals(s.workers[1].verifyCode, pending.getValue(NodeId("W2")).verifyCode)
        assertEquals(Worker.State.AWAITING_APPROVAL, s.workers[0].state)

        s.c.approve(NodeId("W1"))
        s.c.deny(NodeId("W2"))
        advanceTimeBy(500)
        assertEquals(Worker.State.ACTIVE, s.workers[0].state)
        assertEquals(Worker.State.DENIED, s.workers[1].state)

        val j = job()
        assertEquals(j.runLocally(inner), s.c.runJob(j))
        assertEquals(setOf(NodeId("W1")), s.c.tasksCompletedBy().keys)
        advanceTimeBy(10_000)
        assertEquals(1, s.c.events.count { it is CoordinatorEvent.JoinRequested && it.node == NodeId("W2") }, "denied phone must not come back")
        assertEquals(0, s.workers[1].tasksExecuted)
    }

    @Test
    fun approvedPhoneThatReconnects_isReadmittedWithoutAnotherTap() = runTest {
        val s = setup(workers = 1, config = MeshConfig(requireApproval = true))
        advanceTimeBy(1_000)
        s.c.approve(NodeId("W1"))
        advanceTimeBy(500)
        s.cT.disconnect(NodeId("W1"))
        advanceTimeBy(3_000) // back-off, rediscovery, new handshake with a NEW link key
        assertEquals(Worker.State.ACTIVE, s.workers[0].state)
        assertEquals(listOf(NodeId("W1")), s.c.aliveWorkers)
        assertEquals(1, s.c.events.count { it is CoordinatorEvent.JoinRequested })
    }

    @Test
    fun dataMinimisation_workersDeleteResultsWhenTheJobEnds() = runTest {
        val s = setup(workers = 2)
        s.c.runJob(job())
        assertTrue(s.workers.sumOf { it.tasksExecuted } > 0)
        advanceTimeBy(500) // JobDone travels
        s.workers.forEach { assertEquals(Worker.HeldData(0, 0, 0), it.heldData()) }
    }

    @Test
    fun dataMinimisation_workersDropEverythingWhenNoCoordinatorComesBack() = runTest {
        val s = setup(workers = 2, costMs = 1_000)
        val running = backgroundScope.async { s.c.runJob(job(tiles = 12)) }
        advanceTimeBy(2_500) // mid-job: workers hold results and have tasks queued
        assertTrue(s.workers.any { it.heldData().cachedResults > 0 || it.heldData().running > 0 })
        s.net.kill(NodeId("C"), notifyPeers = true)
        // Feature #3: results are held for a while, in case a new coordinator takes over and needs them...
        advanceTimeBy(5_000)
        assertTrue(s.workers.any { it.heldData().cachedResults > 0 }, "held for a possible new coordinator")
        val executed = s.workers.sumOf { it.tasksExecuted }
        // ...but nothing new starts for nobody, and once the hold time passes with no coordinator, everything is deleted.
        advanceTimeBy(60_000)
        assertEquals(executed, s.workers.sumOf { it.tasksExecuted }, "no new work without a coordinator")
        s.workers.forEach { assertEquals(Worker.HeldData(0, 0, 0), it.heldData()) }
        assertFalse(running.isCompleted)
    }

    // ---------------- Fewer false "dead" calls ----------------

    /** A phone whose radio regularly stalls 2.5 s (big transfers), then once for 6 s. It never actually dies. */
    private fun TestScope.jitteryPhone(adaptive: Boolean): Setup {
        val s = setup(workers = 1, config = MeshConfig(adaptiveFailureDetector = adaptive))
        advanceTimeBy(1_000)
        repeat(8) {
            advanceTimeBy(5_000)
            s.net.stallRadio(NodeId("W1"), 2_500)
        }
        advanceTimeBy(5_000)
        s.net.stallRadio(NodeId("W1"), 6_000)
        advanceTimeBy(12_000)
        return s
    }

    @Test
    fun fixedThresholds_wronglyDeclareAJitteryPhoneDead() = runTest {
        val s = jitteryPhone(adaptive = false)
        assertTrue(s.c.events.any { it is CoordinatorEvent.NodeDead }, "baseline: the old detector gives a false 'dead'")
    }

    @Test
    fun adaptiveDetector_keepsTheJitteryPhone() = runTest {
        val s = jitteryPhone(adaptive = true)
        assertTrue(s.c.events.none { it is CoordinatorEvent.NodeDead }, "events: ${s.c.events.filter { it !is CoordinatorEvent.Rejected }}")
        assertEquals(listOf(NodeId("W1")), s.c.aliveWorkers)
    }

    @Test
    fun adaptiveDetector_stillCatchesARealDeath_steadyIn5s_jitteryWithinTheCap() = runTest {
        val steady = setup(workers = 1)
        advanceTimeBy(3_000)
        val t0 = testScheduler.currentTime
        steady.net.kill(NodeId("W1"))
        advanceTimeBy(12_000)
        val d1 = steady.c.events.filterIsInstance<CoordinatorEvent.NodeDead>().single()
        assertTrue(d1.at - t0 in 4_000..5_200, "steady link keeps the measured 5 s detection: ${d1.at - t0}")

        val jittery = jitteryPhone(adaptive = true)
        val t1 = testScheduler.currentTime
        jittery.net.kill(NodeId("W1"))
        advanceTimeBy(15_000)
        val d2 = jittery.c.events.filterIsInstance<CoordinatorEvent.NodeDead>().single()
        assertTrue(d2.at - t1 <= 10_200, "never slower than maxDeadAfterMs: ${d2.at - t1}")
        println("BENCH spike=mesh env=fake metric=detect_ms_jittery_adaptive value=${d2.at - t1}")
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}
