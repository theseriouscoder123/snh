package dev.snh26.mesh

import dev.snh26.mesh.hop.HopHeader
import dev.snh26.mesh.hop.HopKinds
import dev.snh26.mesh.hop.HopRouter
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.RelayBoard
import dev.snh26.mesh.relay.RelayKinds
import dev.snh26.mesh.relay.RelayMessage
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Multi-hop: group packets reach phones out of the coordinator's radio range by hopping through phones in between.
 * env=fake (FakeNetwork, virtual time).
 */
class HopTest {
    // ---------- The router on its own: phones wired in memory ----------

    private class Wire(val routers: Map<String, HopRouter>) {
        val got = mutableMapOf<String, MutableList<Pair<HopHeader, Int>>>()
    }

    /** Routers named after [links] ("A-B" = A and B hear each other), delivering straight into each other. */
    private fun TestScope.wire(vararg links: String, maxHops: Int = HopRouter.DEFAULT_MAX_HOPS): Wire {
        val names = links.flatMap { it.split('-') }.toSortedSet()
        val routers = names.associateWith { HopRouter(it, { testScheduler.currentTime }, { 0L }, maxHops = maxHops) }
        val w = Wire(routers)
        routers.forEach { (name, r) ->
            r.ports = {
                links.map { it.split('-') }.filter { name in it }.map { pair ->
                    val other = pair.first { it != name }
                    object : HopRouter.Port {
                        override val key = "$name>$other"
                        override val peer = other
                        override suspend fun send(packet: ByteArray) {
                            backgroundScope.launch { routers.getValue(other).receive("$other>$name", packet) }
                        }
                    }
                }
            }
            r.onDeliver = { h, _, hops -> w.got.getOrPut(name) { mutableListOf() } += h to hops }
        }
        return w
    }

    @Test
    fun aMessageWalksDownALine_onePhoneAtATime() = runTest {
        val w = wire("A-B", "B-C", "C-D")
        w.routers.getValue("A").send(HopKinds.CHAT, "hello".encodeToByteArray())
        runCurrent()
        assertEquals(listOf(1), w.got.getValue("B").map { it.second })
        assertEquals(listOf(2), w.got.getValue("C").map { it.second })
        assertEquals(listOf(3), w.got.getValue("D").map { it.second }, "D, three hops away, got it once")
        assertNull(w.got["A"], "never comes back to the sender")
        val reach = w.routers.getValue("D").reachable().single { it.name == "A" }
        assertEquals(3, reach.hops)
        assertEquals("C", reach.via)
    }

    @Test
    fun aLoopDeliversOnce_andTheCopyIsDropped() = runTest {
        // A square with a diagonal: every phone gets the packet along several paths.
        val w = wire("A-B", "B-C", "C-D", "D-A", "A-C")
        w.routers.getValue("A").send(HopKinds.CHAT)
        runCurrent()
        listOf("B", "C", "D").forEach { assertEquals(1, w.got.getValue(it).size, "$it got it exactly once") }
        assertTrue(w.routers.values.sumOf { it.duplicates } > 0, "the extra copies were seen and dropped")
    }

    @Test
    fun theHopLimitStopsAPacket() = runTest {
        val w = wire("A-B", "B-C", "C-D", maxHops = 2)
        w.routers.getValue("A").send(HopKinds.CHAT)
        runCurrent()
        assertNotNull(w.got["C"])
        assertNull(w.got["D"], "three hops is over the limit of two")
    }

    @Test
    fun aMessageForOnePhoneStopsThere_andOthersOnlyPassItOn() = runTest {
        val w = wire("A-B", "B-C", "C-D")
        w.routers.getValue("A").send(HopKinds.CHAT, to = "C")
        runCurrent()
        assertNull(w.got["B"], "B relays it but doesn't get it")
        assertEquals(1, w.got.getValue("C").size)
        assertNull(w.got["D"], "nothing travels past the phone it was for")
    }

    // ---------- Whole phones on FakeNetwork: K = coordinator, B = in range, F = out of K's range ----------

    private class Phone(val node: MeshNode) {
        val got = mutableListOf<Triple<HopHeader, String, Int>>()
        val boards = mutableListOf<RelayBoard>()
    }

    private fun TestScope.group(
        extended: Boolean,
        far: List<Pair<String, String>> = listOf("F" to "482913"),
        coordinator: String = "K",
    ): Pair<FakeNetwork, Map<String, Phone>> {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        val phones = linkedMapOf<String, Phone>()
        fun phone(name: String, code: String): Phone {
            lateinit var p: Phone
            val node = MeshNode(
                net.node(name), backgroundScope, MeshSecret(code),
                { Capabilities(4, 4096, false, false, 80, false, "fake", listOf(TaskKinds.HASH)) },
                emptyMap(), MeshConfig(extendedRange = extended), clock, "fake",
                onRelayBoard = { p.boards += it },
                onHop = { h, payload, hops -> p.got += Triple(h, payload.decodeToString(), hops) },
                wallClock = { 0L },
            )
            p = Phone(node)
            phones[name] = p
            return p
        }
        phone(coordinator, "482913").node.startCoordinator()
        phone("B", "482913").node.startWorker()
        far.forEach { (name, code) ->
            net.outOfRange(coordinator, name)
            phone(name, code).node.startWorker()
        }
        return net to phones
    }

    @Test
    fun aPhoneOutOfTheCoordinatorsRange_chatsWithTheGroupThroughAPhoneInBetween() = runTest {
        val (_, p) = group(extended = true)
        advanceTimeBy(12_000) // joins, hop links, a couple of beacons
        val k = p.getValue("K").node
        val f = p.getValue("F").node
        assertEquals(setOf("B"), k.coordinator!!.hopPeers().map { it.second }.toSet(), "only B is in K's range")
        assertTrue("B" in f.hopNeighbours, "F linked to B over a hop link")
        val fAtK = k.hop.reachable().single { it.name == "F" }
        assertEquals(2, fAtK.hops)
        assertEquals("B", fAtK.via)
        assertEquals("relay", fAtK.role, "F says it is out of the coordinator's range")

        f.hopSend(HopKinds.CHAT, "water point at the school".encodeToByteArray())
        k.hopSend(HopKinds.CHAT, "received, sending help".encodeToByteArray())
        advanceTimeBy(2_000)
        assertEquals(listOf("water point at the school" to 2),
            p.getValue("K").got.filter { it.first.kind == HopKinds.CHAT }.map { it.second to it.third })
        assertEquals(listOf("received, sending help" to 2),
            p.getValue("F").got.filter { it.first.kind == HopKinds.CHAT }.map { it.second to it.third })
        assertEquals(2, p.getValue("B").got.count { it.first.kind == HopKinds.CHAT }, "B, in between, sees both")
    }

    @Test
    fun anSosFromOutOfRange_hopsIntoTheGroupsOutbox() = runTest {
        val (_, p) = group(extended = true)
        advanceTimeBy(12_000)
        val sos = RelayMessage("sos-1", "F", RelayKinds.SOS, "Injured, need help", to = "+910000000000", at = 0)
        p.getValue("F").node.relayPost(sos)
        advanceTimeBy(3_000)
        val posted = p.getValue("K").boards.lastOrNull()?.messages?.singleOrNull { it.id == "sos-1" }
        assertNotNull(posted, "the SOS reached the coordinator's outbox")
        assertEquals("F", posted.from)
        assertEquals(RelayKinds.SOS, posted.kind)
    }

    @Test
    fun aPhoneWithTheWrongPairingCode_getsNoHopLink_andHearsNothing() = runTest {
        val (_, p) = group(extended = true, far = listOf("F" to "482913", "X" to "111111"))
        advanceTimeBy(12_000)
        assertTrue("X" !in p.getValue("B").node.hopNeighbours && "X" !in p.getValue("F").node.hopNeighbours)
        p.getValue("K").node.hopSend(HopKinds.CHAT, "group only".encodeToByteArray())
        advanceTimeBy(2_000)
        assertTrue(p.getValue("X").got.isEmpty(), "the outsider received nothing")
        assertTrue(p.getValue("K").node.hop.reachable().none { it.name == "X" })
        assertTrue(p.getValue("F").got.any { it.second == "group only" }, "the member out of range still got it")
    }

    @Test
    fun withoutExtendedRange_theFarPhoneIsCutOff_butChatStillWorksInRange() = runTest {
        val (_, p) = group(extended = false)
        advanceTimeBy(12_000)
        p.getValue("B").node.hopSend(HopKinds.CHAT, "hi".encodeToByteArray())
        advanceTimeBy(2_000)
        assertEquals(listOf("hi" to 1), p.getValue("K").got.filter { it.first.kind == HopKinds.CHAT }.map { it.second to it.third })
        assertTrue(p.getValue("F").got.isEmpty(), "control: with no hop links, F is unreachable")
    }

    @Test
    fun aCoordinatorWhoseNameSortsFirst_stillAdmitsEveryPhoneInRange() = runTest {
        // Regression (found in the in-app simulator): the coordinator used to open hop links to phones that sort after
        // it, which took over their coordinator link, so they never joined.
        val (_, p) = group(extended = true, coordinator = "A")
        advanceTimeBy(12_000)
        val a = p.getValue("A").node
        assertEquals(setOf("B"), a.coordinator!!.hopPeers().map { it.second }.toSet(), "B joined the coordinator")
        assertEquals(2, a.hop.reachable().single { it.name == "F" }.hops, "F still reaches it through B")
    }
}
