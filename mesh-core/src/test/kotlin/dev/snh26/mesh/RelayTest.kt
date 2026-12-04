package dev.snh26.mesh

import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.RelayBoard
import dev.snh26.mesh.relay.Outbox
import dev.snh26.mesh.relay.Relay
import dev.snh26.mesh.relay.RelayKinds
import dev.snh26.mesh.relay.RelayMessage
import dev.snh26.mesh.relay.RelayState
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Feature #10 on the JVM: messages wait for a phone with signal, go out through it as SMS, and move to another phone
 * when the sender loses signal or disappears. "SMS" here is a fake sender that records the text. env=fake.
 */
class RelayTest {
    private val secret = MeshSecret("482913")

    private class Phone(val name: String) {
        var signal = false
        /** Seconds the (fake) radio takes to send. */
        var sendMs = 2_000L
        val texts = mutableListOf<String>()
        var board: RelayBoard? = null
        lateinit var node: MeshNode
    }

    private class Mesh(val net: FakeNetwork, val phones: Map<String, Phone>, val logs: MutableList<String>) {
        operator fun get(name: String) = phones.getValue(name)
    }

    /** C coordinates; A, B and W are workers. [signal] = phones that start with mobile signal. */
    private fun TestScope.mesh(signal: Set<String>): Mesh {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        val logs = mutableListOf<String>()
        val cores = mapOf("C" to 4, "A" to 8, "B" to 6, "W" to 2)
        val phones = cores.keys.associateWith { Phone(it) }
        for ((name, p) in phones) {
            p.signal = name in signal
            p.node = MeshNode(
                net.node(name), backgroundScope, secret,
                { Capabilities(cores.getValue(name), 4096, false, false, 80, false, "fake", if (p.signal) listOf(TaskKinds.SMS) else emptyList()) },
                emptyMap(), MeshConfig(), clock, "fake", { synchronized(logs) { logs += "$name $it" } },
                smsSender = { m ->
                    delay(p.sendMs)
                    if (!p.signal) "no signal" else { p.texts += Relay.smsText(m, name, ZoneOffset.UTC); null }
                },
                onRelayBoard = { p.board = it },
            )
        }
        phones.getValue("C").node.startCoordinator()
        phones.filterKeys { it != "C" }.values.forEach { it.node.startWorker() }
        return Mesh(net, phones, logs)
    }

    private fun sos(from: String, id: String = "m1") =
        RelayMessage(id, from, RelayKinds.SOS, "twisted ankle", to = "+919800000000", lat = 18.520412, lon = 73.856744, accuracyM = 12, at = 1_764_844_320_000)

    private fun Mesh.stateOf(id: String, on: String = "C") = this[on].board?.messages?.firstOrNull { it.id == id }

    @Test
    fun messageFromAPhoneWithoutSignal_goesOutThroughThePhoneWithSignal() = runTest {
        val m = mesh(signal = setOf("A"))
        advanceTimeBy(3_000)
        val postedAt = testScheduler.currentTime
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(10_000)
        assertEquals(1, m["A"].texts.size)
        val text = m["A"].texts.single()
        assertTrue(text.startsWith("SOS from W: twisted ankle."), text)
        assertTrue("https://maps.google.com/?q=18.52041,73.85674" in text && "Sent via A" in text, text)
        // Every phone sees it as sent, via A; W no longer holds it.
        assertEquals(RelayState.SENT, m.stateOf("m1", on = "W")?.state)
        assertEquals("A", m.stateOf("m1", on = "B")?.via)
        assertTrue(m["W"].node.unconfirmedRelay().isEmpty())
        val ms = m.logs.first { "relay_delivery_ms" in it }
        println("BENCH spike=mesh env=fake metric=relay_delivery_ms ${ms.substringAfter("metric=relay_delivery_ms ")} posted_at=$postedAt fake_send_ms=2000")
    }

    @Test
    fun noSignalAnywhere_messageWaits_thenTheFirstPhoneToGetSignalSendsIt() = runTest {
        val m = mesh(signal = emptySet())
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(30_000)
        assertEquals(RelayState.WAITING, m.stateOf("m1", on = "W")?.state, "queued, not lost")
        assertTrue(m.phones.values.all { it.texts.isEmpty() })
        m["B"].signal = true // B walks into signal; its next heartbeat says so
        advanceTimeBy(10_000)
        assertEquals(1, m["B"].texts.size)
        assertEquals("B", m.stateOf("m1")?.via)
    }

    @Test
    fun senderLosesSignalWhileSending_anotherPhoneSendsIt() = runTest {
        val m = mesh(signal = setOf("A", "B"))
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(500) // A (first by name) has started sending
        m["A"].signal = false // A walks behind the ridge
        advanceTimeBy(15_000)
        assertTrue(m["A"].texts.isEmpty())
        assertEquals(1, m["B"].texts.size)
        val s = m.stateOf("m1")!!
        assertEquals(RelayState.SENT, s.state)
        assertEquals(2, s.attempts)
    }

    @Test
    fun senderDisappearsBeforeConfirming_messageIsSentByAnotherPhone() = runTest {
        val m = mesh(signal = setOf("A", "B"))
        m["A"].sendMs = 30_000 // A's send never confirms before it is cut off
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(1_000)
        m.net.kill(NodeId("A"))
        advanceTimeBy(15_000) // A declared dead after 5 s of silence, its message goes back in the queue
        assertEquals(1, m["B"].texts.size)
        assertEquals("B", m.stateOf("m1")?.via)
        // At-least-once: A (cut off, not dead) may still finish its own send later. For an SOS a duplicate beats a loss.
    }

    @Test
    fun aRepeatedRequestToTheSamePhone_isNotTextedTwice() = runTest {
        val m = mesh(signal = setOf("A"))
        m["A"].sendMs = 70_000 // slower than the outbox's 60 s timeout: the coordinator asks A again
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(100_000)
        assertEquals(1, m["A"].texts.size, "asked twice, texted once")
        assertEquals(RelayState.SENT, m.stateOf("m1")?.state)
        assertTrue(m.logs.count { "relay_send id=m1 via=A" in it } >= 2)
    }

    @Test
    fun coordinatorLost_unsentMessagesArePostedAgainToTheNextCoordinator() = runTest {
        val m = mesh(signal = emptySet())
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(3_000)
        assertEquals(RelayState.WAITING, m.stateOf("m1", on = "W")?.state)
        m.net.kill(NodeId("C"))
        advanceTimeBy(40_000) // A (most cores) takes over; W rejoins it and posts its message again
        assertTrue(m["A"].node.coordinator != null, "A took over")
        m["B"].signal = true
        advanceTimeBy(15_000)
        assertEquals(1, m["B"].texts.size)
        assertTrue(m["W"].node.unconfirmedRelay().isEmpty())
    }

    @Test
    fun aPhoneCannotPostAsAnotherPhone() = runTest {
        val m = mesh(signal = setOf("A"))
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos(from = "B"))
        advanceTimeBy(10_000)
        assertEquals("W", m.stateOf("m1")?.from, "the coordinator uses the authenticated sender's name")
        assertTrue(m["A"].texts.single().startsWith("SOS from W"))
    }

    @Test
    fun positionsAreSharedOnlyFromPostedMessages_andTheNumberNeverReachesTheBoard() = runTest {
        val m = mesh(signal = setOf("A"))
        advanceTimeBy(3_000)
        m["W"].node.relayPost(sos("W"))
        advanceTimeBy(5_000)
        val board = m["B"].board!!
        assertEquals(listOf("W"), board.positions.map { it.phone })
        assertTrue(board.toString().contains("+919800000000").not(), "phone number not broadcast")
    }

    // ---- Outbox rules (no network) ----

    private fun msg(id: String, kind: String = RelayKinds.CHECK_IN) = RelayMessage(id, "W", kind, "", "+91980000000")

    @Test
    fun outbox_sosFirst_thenOldest_andARetryAvoidsThePhoneThatFailed() {
        val o = Outbox()
        o.post(msg("c1"), now = 0)
        o.post(msg("s1", RelayKinds.SOS), now = 10)
        o.post(msg("c2"), now = 20)
        assertEquals(listOf("s1", "c1", "c2"), o.plan(30, listOf("A")).map { it.first.id })
        assertEquals(null, o.done("s1", "A", "no signal", 40))
        val retry = o.plan(50, listOf("A", "B"))
        assertEquals(listOf("s1" to "B"), retry.map { it.first.id to it.second })
        assertEquals(60L - 10, o.done("s1", "B", null, 60))
        assertEquals(null, o.done("s1", "B", null, 70), "a second confirmation changes nothing")
    }

    @Test
    fun outbox_departedSenderAndSilentSenderBothGoBackInTheQueue() {
        val o = Outbox(sendTimeoutMs = 60_000)
        o.post(msg("a"), 0)
        o.post(msg("b"), 0)
        o.plan(0, listOf("A"))
        o.retain(present = setOf("B"))
        assertTrue(o.statuses().all { it.state == RelayState.WAITING })
        o.plan(1_000, listOf("B"))
        o.expire(61_000)
        assertTrue(o.statuses().all { it.state == RelayState.WAITING && it.note == "no answer from B" })
        assertTrue(o.plan(61_000, emptyList()).isEmpty(), "nobody with signal: stays queued")
        assertEquals(2, o.waitingCount())
    }

    @Test
    fun smsText_isShortAndHasAMapLink() {
        val t = Relay.smsText(sos("Pixel"), via = "A31", zone = ZoneOffset.UTC)
        assertEquals(
            "SOS from Pixel: twisted ankle. At 18.52041,73.85674 (±12 m) 10:32 https://maps.google.com/?q=18.52041,73.85674 Sent via A31 (DeviceMesh)",
            t,
        )
        assertTrue(t.length <= 160)
        val noFix = Relay.smsText(RelayMessage("x", "M04", RelayKinds.CHECK_IN, "", "1", at = 0), via = "M04")
        assertEquals("Check-in from M04. (DeviceMesh)", noFix)
        assertTrue(Relay.validNumber("+91 98000 00000") && !Relay.validNumber("12ab") && !Relay.validNumber("123"))
    }
}
