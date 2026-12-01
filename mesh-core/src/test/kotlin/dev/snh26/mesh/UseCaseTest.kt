package dev.snh26.mesh

import dev.snh26.mesh.job.Gateway
import dev.snh26.mesh.job.GatewayRequest
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.PhotoAnalysis
import dev.snh26.mesh.job.PhotoLabel
import dev.snh26.mesh.job.PhotoResult
import dev.snh26.mesh.job.SimulatedCostExecutor
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UseCaseTest {
    private val key = MeshSecret("482913")
    private fun caps(vararg kinds: String) =
        Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "wifi", kinds = kinds.toList())

    // ---------- A. Mandelbrot ----------

    @Test
    fun tilesCoverEveryPixelExactlyOnce_evenWithUnevenSizes() {
        val tiles = Mandelbrot.tiles(width = 101, height = 67, tilesX = 4, tilesY = 3)
        val seen = IntArray(101 * 67)
        tiles.forEach { t -> for (y in t.y until t.y + t.h) for (x in t.x until t.x + t.w) seen[y * 101 + x]++ }
        assertTrue(seen.all { it == 1 })
        assertEquals((0 until 12).toList(), tiles.map { it.index })
    }

    @Test
    fun tiledRenderEqualsSingleRender() {
        val tiled = Mandelbrot.tiles(120, 90, tilesX = 5, tilesY = 4, maxIter = 300)
        val whole = Mandelbrot.tiles(120, 90, tilesX = 1, tilesY = 1, maxIter = 300)
        val assembled = Mandelbrot.assemble(tiled, tiled.map(Mandelbrot::render))
        assertContentEquals(Mandelbrot.render(whole.single()), assembled)
        assertTrue(assembled.toSet().size > 10, "seahorse valley should produce many distinct iteration bands")
    }

    @Test
    fun mandelbrotJobAcrossTheMeshEqualsLocalRender() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake")
        val kinds = arrayOf(TaskKinds.MANDELBROT)
        val ws = (1..3).map { i ->
            Worker(net.node("W$i"), backgroundScope, key, { caps(*kinds) },
                mapOf(TaskKinds.MANDELBROT to Mandelbrot.executor), clock = clock)
        }
        c.start(); ws.forEach { it.start() }
        val tiles = Mandelbrot.tiles(96, 64, 4, 4, maxIter = 200)
        val results = c.run(Mandelbrot.job("frac", tiles))
        assertContentEquals(Mandelbrot.assemble(tiles, tiles.map(Mandelbrot::render)), Mandelbrot.assemble(tiles, results))
        assertTrue(ws.count { it.tasksExecuted > 0 } >= 2, "tiles should be spread over several phones")
    }

    @Test
    fun colourBandsAreMonotonicAndUseTheWholeRange() {
        val bands = Mandelbrot.bandTable(2_000).map { it.toInt() and 0xff }
        assertEquals(1, bands.first())
        assertTrue(bands.last() >= 254)
        assertTrue(bands.zipWithNext().all { (a, b) -> b >= a }, "more iterations never maps to an earlier colour")
    }

    // ---------- Capability negotiation ----------

    @Test
    fun fetchTasksOnlyGoToThePhoneWithInternet() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake")
        val fakeHttp = Gateway.executor({ _ -> 204 to "" }, clock)
        val gateway = Worker(net.node("GW"), backgroundScope, key, { caps(TaskKinds.HASH, TaskKinds.FETCH) },
            mapOf(TaskKinds.FETCH to fakeHttp), clock = clock)
        val offline = Worker(net.node("OFF"), backgroundScope, key, { caps(TaskKinds.HASH) },
            mapOf(TaskKinds.FETCH to fakeHttp), clock = clock) // has the code, but doesn't advertise internet
        c.start(); gateway.start(); offline.start()

        val results = c.run(Gateway.job("g", List(6) { GatewayRequest.InternetCheck }))
        assertTrue(results.map(Gateway::decodeResponse).all { it.ok && it.status == 204 })
        assertEquals(6, gateway.tasksExecuted)
        assertEquals(0, offline.tasksExecuted)
    }

    @Test
    fun jobWaitsUntilAPhoneGainsTheCapability() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake")
        var online = false // flips later, like a phone getting mobile data back; heartbeats carry the new kinds
        val w = Worker(net.node("W"), backgroundScope, key,
            { if (online) caps(TaskKinds.FETCH) else caps(TaskKinds.HASH) },
            mapOf(TaskKinds.FETCH to Gateway.executor({ _ -> 204 to "" }, clock)), clock = clock)
        c.start(); w.start()
        advanceTimeBy(500)

        val job = async { c.run(Gateway.job("g", listOf(GatewayRequest.InternetCheck))) }
        advanceTimeBy(3_000)
        assertFalse(job.isCompleted)
        assertTrue(c.events.any { it is CoordinatorEvent.NoCapablePhone && it.kind == TaskKinds.FETCH })

        online = true
        assertTrue(Gateway.decodeResponse(job.await().single()).ok)
    }

    @Test
    fun coordinatorWithoutInternetNeverRunsFetchItself() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        var localRan = 0
        val local = LocalCompute({ caps(TaskKinds.HASH) }, mapOf(TaskKinds.FETCH to TaskExecutor { localRan++; ByteArray(0) }))
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake", local = local)
        val gw = Worker(net.node("GW"), backgroundScope, key, { caps(TaskKinds.FETCH) },
            mapOf(TaskKinds.FETCH to SimulatedCostExecutor(100, Gateway.executor({ _ -> 204 to "" }, clock))), clock = clock)
        c.start(); gw.start()
        c.run(Gateway.job("g", List(4) { GatewayRequest.InternetCheck }))
        assertEquals(0, localRan)
        assertEquals(setOf(NodeId("GW")), c.tasksCompletedBy().keys)
    }

    @Test
    fun coordinatorThatGainsInternetStartsAWaitingFetchJobItself() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        var online = false
        val local = LocalCompute(
            { if (online) caps(TaskKinds.FETCH) else caps(TaskKinds.HASH) },
            mapOf(TaskKinds.FETCH to Gateway.executor({ _ -> 204 to "" }, clock)),
        )
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake", local = local)
        c.start()
        val job = async { c.run(Gateway.job("g", listOf(GatewayRequest.InternetCheck))) }
        advanceTimeBy(2_000)
        assertFalse(job.isCompleted)
        online = true // no heartbeat for the coordinator's own phone: the tick must notice
        assertTrue(Gateway.decodeResponse(job.await().single()).ok)
    }

    // ---------- B. Gateway security ----------

    @Test
    fun gatewayAllowListBlocksEverythingElse() {
        assertTrue(Gateway.isAllowed(Gateway.urlFor(GatewayRequest.Weather(19.07, 72.88, "Mumbai"))))
        assertTrue(Gateway.isAllowed(Gateway.urlFor(GatewayRequest.InternetCheck)))
        assertFalse(Gateway.isAllowed("http://api.open-meteo.com/v1/forecast")) // not HTTPS
        assertFalse(Gateway.isAllowed("https://evil.example.com/"))
        assertFalse(Gateway.isAllowed("https://api.open-meteo.com@evil.example.com/")) // user-info trick
        assertFalse(Gateway.isAllowed("https://api.open-meteo.com.evil.example.com/"))
        assertFalse(Gateway.isAllowed("https://api.open-meteo.com:8443/"))
        assertFalse(Gateway.isAllowed("not a url"))
    }

    @Test
    fun gatewayExecutorReportsErrorsInsteadOfCrashing() = runTest {
        val bad = Gateway.executor({ _ -> error("no route to host") })
        val r = Gateway.decodeResponse(bad.execute(Gateway.encode(GatewayRequest.InternetCheck)))
        assertFalse(r.ok)
        assertEquals("no route to host", r.error)

        val outOfRange = Gateway.decodeResponse(
            Gateway.executor({ _ -> 200 to "" }).execute(Gateway.encode(GatewayRequest.Weather(123.0, 0.0, "nowhere"))),
        )
        assertFalse(outOfRange.ok)
    }

    @Test
    fun gatewayCapsResponseSize() = runTest {
        val huge = "x".repeat(100_000)
        val r = Gateway.decodeResponse(Gateway.executor({ _ -> 200 to huge }).execute(Gateway.encode(GatewayRequest.InternetCheck)))
        assertEquals(Gateway.MAX_BODY_CHARS, r.body.length)
    }

    // ---------- E. Photo analysis ----------

    @Test
    fun photoResultRoundTripsAndSearches() {
        val r = PhotoResult(listOf(PhotoLabel("Dog", 0.92f), PhotoLabel("Grass", 0.71f)), "EXIT gate 4", ms = 230)
        val back = PhotoAnalysis.decode(PhotoAnalysis.encode(r))
        assertEquals(r, back)
        assertTrue(PhotoAnalysis.matches(back, "dog"))
        assertTrue(PhotoAnalysis.matches(back, "gate"))
        assertTrue(PhotoAnalysis.matches(back, " "))
        assertFalse(PhotoAnalysis.matches(back, "cat"))
    }
}
