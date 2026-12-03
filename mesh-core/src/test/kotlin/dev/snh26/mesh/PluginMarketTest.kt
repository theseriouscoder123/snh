package dev.snh26.mesh

import com.dylibso.chicory.wabt.Wat2Wasm
import dev.snh26.mesh.job.FractalTile
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.plugin.PluginPackage
import dev.snh26.mesh.plugin.PluginShelf
import dev.snh26.mesh.plugin.WasmPlugin
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Feature #5 on the JVM: a signed plugin shared phone to phone over the mesh, checked on every phone, installed only
 * where the user accepts, and then scheduled like any built-in ability. Plus what happens with bad plugins. env=fake.
 * Plugins run in Chicory here (on phones: the WebView); their time limit is real time, not the test's virtual time.
 */
class PluginMarketTest {
    private val secret = MeshSecret("482913")
    private val publisher = PluginPackage.newPublisherKeys()
    private fun wasm(id: String) = Wat2Wasm.parse(File("../plugins/$id/plugin.wat"))
    private fun signed(id: String, version: Int = 1, code: ByteArray = wasm(id), keys: java.security.KeyPair = publisher) =
        PluginPackage.sign(id, id, version, "test", code, keys.private, keys.public).encode()

    /** Runs plugins in Chicory with a 1.5 s limit, on a real thread so the limit is real time. */
    private val runtime: (PluginPackage) -> TaskExecutor = { pkg ->
        val p = WasmPlugin(pkg.wasm, WasmPlugin.Limits(timeoutMs = 1_500))
        TaskExecutor { input -> withContext(Dispatchers.Default) { p.run(input) } }
    }

    private class Phone(val node: MeshNode, val shelf: PluginShelf, val offers: MutableList<Pair<ByteArray, String>>, val ran: MutableMap<String, Int>)

    private fun TestScope.mesh(vararg workers: String): Map<String, Phone> {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 30, latencyJitterMs = 5))
        val phones = linkedMapOf<String, Phone>()
        for (name in listOf("C") + workers) {
            val shelf = PluginShelf(null, runtime)
            val offers = mutableListOf<Pair<ByteArray, String>>()
            val ran = mutableMapOf<String, Int>()
            val live = shelf.withBuiltIns(emptyMap())
            // Counts executions per kind on this phone, whatever the plugin.
            val counted = object : AbstractMap<String, TaskExecutor>() {
                override val entries get() = live.entries
                override fun get(key: String): TaskExecutor? = live[key]?.let { e ->
                    TaskExecutor { input -> ran[key] = (ran[key] ?: 0) + 1; e.execute(input) }
                }
            }
            val node = MeshNode(
                net.node(name), backgroundScope, secret,
                { Capabilities(4, 4096, false, false, 80, false, "fake", shelf.kinds()) }, counted,
                MeshConfig(speculation = false), clock, "fake",
                onPluginOffer = { pkg, from -> offers += pkg to from },
            )
            phones[name] = Phone(node, shelf, offers, ran)
        }
        phones.getValue("C").node.startCoordinator()
        workers.forEach { phones.getValue(it).node.startWorker() }
        return phones
    }

    private val tiles = Mandelbrot.tiles(96, 64, 4, 2, maxIter = 200)

    @Test
    fun sharedFromAWorker_reachesEveryPhone_andOnlyPhonesThatAcceptedRunIt() = runTest {
        val m = mesh("A", "B", "D")
        advanceTimeBy(2_000)
        val a = m.getValue("A")
        a.shelf.install(signed("julia"), trustPublisher = true) // A is where the plugin starts (its user trusts the publisher)
        assertTrue(a.node.sharePlugin(a.shelf.packageBytes("julia")!!))
        advanceTimeBy(1_000)
        for (name in listOf("C", "B", "D")) {
            val offer = m.getValue(name).offers.single()
            assertEquals("A", offer.second, "$name knows who shared it")
            val check = assertIs<PluginShelf.Check.Ok>(m.getValue(name).shelf.check(offer.first))
            assertEquals(false, check.trusted, "a new publisher: the user is asked to confirm its fingerprint")
        }
        assertTrue(a.offers.isEmpty(), "not echoed back to the phone that shared it")
        // C and B accept; D's user declines.
        for (name in listOf("C", "B")) m.getValue(name).shelf.install(m.getValue(name).offers.single().first, trustPublisher = true)
        advanceTimeBy(2_000) // the new ability reaches the coordinator in the next heartbeat

        val c = m.getValue("C").node.coordinator!!
        val job = async { c.runPipeline("julia", listOf(Stage("plugin.julia")), tiles.map(Mandelbrot::pluginInput)) }
        advanceTimeBy(60_000)
        assertContentEquals(Mandelbrot.assemble(tiles, tiles.map(::juliaReference)), Mandelbrot.assemble(tiles, job.await()))
        val ran = m.mapValues { it.value.ran["plugin.julia"] ?: 0 }
        println("BENCH spike=plugins env=fake metric=plugin_job_ok value=1 tiles=${tiles.size} ran=$ran")
        assertEquals(0, ran.getValue("D"), "D declined, so it got no tasks")
        assertTrue(ran.getValue("A") > 0 && ran.getValue("B") > 0 && ran.getValue("C") > 0)
    }

    @Test
    fun removingAPlugin_stopsThatPhoneGettingItsTasks() = runTest {
        val m = mesh("A", "B")
        advanceTimeBy(2_000)
        listOf("A", "B").forEach { m.getValue(it).shelf.install(signed("julia"), trustPublisher = true) }
        m.getValue("B").shelf.remove("julia")
        advanceTimeBy(2_000)
        val c = m.getValue("C").node.coordinator!!
        val job = async { c.runPipeline("julia", listOf(Stage("plugin.julia")), tiles.map(Mandelbrot::pluginInput)) }
        advanceTimeBy(60_000)
        job.await()
        assertEquals(tiles.size, m.getValue("A").ran["plugin.julia"])
        assertEquals(null, m.getValue("B").ran["plugin.julia"])
    }

    @Test
    fun aRunawayPlugin_failsTheJobAfterTwoPhones_andTheMeshKeepsWorking() = runTest {
        val m = mesh("A", "B")
        advanceTimeBy(2_000)
        for (n in listOf("A", "B")) {
            m.getValue(n).shelf.install(signed("spin"), trustPublisher = true) // valid code: nothing to reject up front
            m.getValue(n).shelf.install(signed("julia"), trustPublisher = true)
        }
        advanceTimeBy(2_000)
        val c = m.getValue("C").node.coordinator!!
        val bad = async { runCatching { c.runPipeline("spin", listOf(Stage("plugin.spin")), listOf(ByteArray(4))) } }
        var waited = 0
        while (!bad.isCompleted && waited++ < 200) {
            advanceTimeBy(500)
            Thread.sleep(25) // the time limit is real time
        }
        val e = assertIs<JobFailedException>(bad.await().exceptionOrNull())
        assertTrue("failed on 2 phones" in e.message!! && "longer than" in e.message!!, e.message)
        assertEquals(1, m.getValue("A").ran["plugin.spin"])
        assertEquals(1, m.getValue("B").ran["plugin.spin"])
        println("BENCH spike=plugins env=fake metric=runaway_job_failed value=1 reason=${e.message!!.replace(' ', '_')}")
        // The mesh is free again and the good plugin still works.
        assertTrue(!c.isBusy)
        val good = async { c.runPipeline("julia", listOf(Stage("plugin.julia")), tiles.map(Mandelbrot::pluginInput)) }
        advanceTimeBy(60_000)
        assertEquals(tiles.size, good.await().size)
    }

    @Test
    fun aWorkerSubmittingAPluginJob_getsTheErrorToo() = runTest {
        val m = mesh("A", "B")
        advanceTimeBy(2_000)
        listOf("A", "B").forEach { m.getValue(it).shelf.install(signed("spin"), trustPublisher = true) }
        advanceTimeBy(2_000)
        val job = async { runCatching { m.getValue("A").node.submit("spin", listOf(Stage("plugin.spin")), listOf(ByteArray(4))) } }
        var waited = 0
        while (!job.isCompleted && waited++ < 200) {
            advanceTimeBy(500)
            Thread.sleep(25)
        }
        assertTrue("failed on 2 phones" in job.await().exceptionOrNull()?.message.orEmpty())
    }

    @Test
    fun tamperedPackages_areRejectedBeforeAnyoneIsAsked() {
        val shelf = PluginShelf(null, runtime)
        val good = signed("julia")
        assertIs<PluginShelf.Check.Ok>(shelf.check(good))
        // One byte of code changed on the way (the code is the end of the package).
        val changedCode = good.copyOf().also { it[it.size - 10] = (it[it.size - 10] + 1).toByte() }
        val bad = assertIs<PluginShelf.Check.Bad>(shelf.check(changedCode))
        assertTrue("changed after signing" in bad.reason, bad.reason)
        assertEquals("julia", bad.name)
        // Code and its hash both changed: the signature no longer matches.
        val pkg = PluginPackage.decode(good)
        val evil = pkg.wasm.copyOf().also { it[it.size - 10] = (it[it.size - 10] + 1).toByte() }
        val rehashed = PluginPackage(pkg.manifest.copy(wasmSha256 = PluginPackage.sha256Hex(evil)), pkg.publisherKey, pkg.signature, evil)
        assertTrue("signature" in assertIs<PluginShelf.Check.Bad>(shelf.check(rehashed.encode())).reason)
        assertIs<PluginShelf.Check.Bad>(shelf.check(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun aPluginAskingForHostAccess_isRejectedEvenWhenProperlySigned() {
        val shelf = PluginShelf(null, runtime)
        val bad = assertIs<PluginShelf.Check.Bad>(shelf.check(signed("sneaky")))
        assertTrue("env.http_get" in bad.reason, bad.reason)
        assertFailsWith<IllegalStateException> { shelf.install(signed("sneaky"), trustPublisher = true) }
        assertTrue(shelf.kinds().isEmpty())
    }

    @Test
    fun installRules_consentForNewPublishers_noDowngrade_noHijack_safeIds() {
        val shelf = PluginShelf(null, runtime)
        val e = assertFailsWith<IllegalStateException> { shelf.install(signed("julia"), trustPublisher = false) }
        assertTrue("not trusted" in e.message!!)
        shelf.install(signed("julia", version = 2), trustPublisher = true)
        // Same publisher, now trusted: a later version installs without asking again.
        assertEquals(true, assertIs<PluginShelf.Check.Ok>(shelf.check(signed("julia", version = 3))).trusted)
        assertTrue("older" in assertIs<PluginShelf.Check.Bad>(shelf.check(signed("julia", version = 1))).reason)
        val mallory = PluginPackage.newPublisherKeys()
        val hijack = assertIs<PluginShelf.Check.Bad>(shelf.check(signed("julia", version = 9, keys = mallory)))
        assertTrue("another publisher" in hijack.reason, hijack.reason)
        val traversal = PluginPackage.sign("../../evil", "x", 1, "x", wasm("julia"), publisher.private, publisher.public).encode()
        assertEquals("bad plugin id", assertIs<PluginShelf.Check.Bad>(shelf.check(traversal)).reason)
    }

    @Test
    fun installedPlugins_surviveARestart_butAFileChangedOnDiskIsDropped() {
        val dir = Files.createTempDirectory("shelf").toFile()
        try {
            PluginShelf(dir, runtime).install(signed("julia"), trustPublisher = true)
            assertEquals(listOf("plugin.julia"), PluginShelf(dir, runtime).kinds())
            val f = File(dir, "julia.plugin")
            f.writeBytes(f.readBytes().also { it[it.size - 10] = (it[it.size - 10] + 1).toByte() })
            assertEquals(emptyList(), PluginShelf(dir, runtime).kinds())
            assertTrue(!f.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theLiveExecutorMap_followsInstallsAndRemovals() {
        val shelf = PluginShelf(null, runtime)
        val builtIn = TaskExecutor { it }
        val map = shelf.withBuiltIns(mapOf(TaskKinds.MANDELBROT to builtIn))
        assertEquals(null, map["plugin.julia"])
        shelf.install(signed("julia"), trustPublisher = true)
        assertTrue(map["plugin.julia"] != null && map[TaskKinds.MANDELBROT] === builtIn)
        shelf.remove("julia")
        assertEquals(null, map["plugin.julia"])
    }

    /** Same maths as plugins/julia/plugin.wat, in Kotlin: the plugin's output must match it byte for byte. */
    private fun juliaReference(t: FractalTile): ByteArray {
        val bands = Mandelbrot.bandTable(t.maxIter)
        val scale = 3.2 / t.width.toDouble()
        val out = ByteArray(t.w * t.h)
        var i = 0
        for (py in t.y until t.y + t.h) {
            val y0 = (py - t.height / 2.0) * scale
            for (px in t.x until t.x + t.w) {
                var zr = (px - t.width / 2.0) * scale
                var zi = y0
                var n = 0
                var v: Byte = 0
                while (n < t.maxIter) {
                    val zr2 = zr * zr
                    val zi2 = zi * zi
                    if (zr2 + zi2 > 4) { v = bands[n]; break }
                    zi = 2 * zr * zi + 0.1889
                    zr = zr2 - zi2 + -0.7269
                    n++
                }
                out[i++] = v
            }
        }
        return out
    }
}
