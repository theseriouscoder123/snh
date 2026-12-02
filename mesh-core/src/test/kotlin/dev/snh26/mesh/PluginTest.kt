package dev.snh26.mesh

import com.dylibso.chicory.wabt.Wat2Wasm
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.MeshJob
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.plugin.PluginPackage
import dev.snh26.mesh.plugin.WasmPlugin
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Feature #5 spike: can a WebAssembly plugin run in the mesh, safely and fast enough? Checks correctness against the
 * built-in Kotlin renderer, the sandbox (no host access, memory cap, time cap, traps), and a job split across phones.
 * Timings here are this laptop's JVM (env=jvm), not a phone.
 */
class PluginTest {
    private val mandelbrotWasm: ByteArray by lazy { Wat2Wasm.parse(File("../plugins/mandelbrot/plugin.wat")) }

    private fun wat(src: String) = Wat2Wasm.parse(src)

    /** The minimum a plugin must export, plus [body] inside run. */
    private fun plugin(body: String, memory: String = "1 16", extra: String = "") = wat("""
        (module $extra
          (memory (export "memory") $memory)
          (func (export "alloc") (param i32) (result i32) (i32.const 1024))
          (func (export "run") (param i32 i32) (result i64) $body))
    """)

    @Test
    fun fractalPlugin_rendersExactlyLikeTheBuiltInKotlinRenderer() = runBlocking {
        val p = WasmPlugin(mandelbrotWasm)
        for (t in Mandelbrot.tiles(320, 240, 4, 3, maxIter = 500)) {
            assertContentEquals(Mandelbrot.render(t), p.run(Mandelbrot.pluginInput(t)), "tile ${t.index}")
        }
    }

    @Test
    fun benchmark_pluginVsKotlin_onThisLaptop() = runBlocking {
        val p = WasmPlugin(mandelbrotWasm)
        val tile = Mandelbrot.tiles(100, 75, 1, 1, maxIter = 1_000)[0]
        val input = Mandelbrot.pluginInput(tile)
        repeat(3) { p.runBlocking(input); Mandelbrot.render(tile) } // warm up both (JIT)
        fun bestOf(n: Int, f: () -> Unit) = (1..n).minOf { val t0 = System.nanoTime(); f(); (System.nanoTime() - t0) / 1_000_000 }
        val kotlinMs = bestOf(5) { Mandelbrot.render(tile) }
        val pluginMs = bestOf(5) { p.runBlocking(input) }
        println("BENCH spike=wasm env=jvm metric=tile_ms runtime=kotlin value=$kotlinMs pixels=${tile.w * tile.h} max_iter=${tile.maxIter}")
        println("BENCH spike=wasm env=jvm metric=tile_ms runtime=chicory_interpreter value=$pluginMs pixels=${tile.w * tile.h} max_iter=${tile.maxIter} slowdown=${"%.1f".format(pluginMs.toDouble() / kotlinMs.coerceAtLeast(1))}")
    }

    @Test
    fun pluginAskingForHostAccess_isRejectedBeforeItRuns() {
        val wasi = wat("""
            (module
              (import "wasi_snapshot_preview1" "fd_write" (func (param i32 i32 i32 i32) (result i32)))
              (memory (export "memory") 1 1)
              (func (export "alloc") (param i32) (result i32) (i32.const 0))
              (func (export "run") (param i32 i32) (result i64) (i64.const 0)))
        """)
        val e = assertFailsWith<WasmPlugin.Rejected> { WasmPlugin(wasi) }
        assertTrue("fd_write" in e.message!!)
    }

    @Test
    fun garbageAndIncompletePluginsAreRejected() {
        assertFailsWith<WasmPlugin.Rejected> { WasmPlugin(byteArrayOf(1, 2, 3, 4)) }
        assertFailsWith<WasmPlugin.Rejected> { WasmPlugin(wat("""(module (memory (export "memory") 1 1))""")) }
        // No declared memory maximum: refused, because the Android runtime (WebView) only enforces the declared one.
        assertFailsWith<WasmPlugin.Rejected> { WasmPlugin(plugin("(i64.const 0)", memory = "1")) }
    }

    @Test
    fun infiniteLoop_isStoppedByTheTimeLimit() = runBlocking {
        val p = WasmPlugin(plugin("(loop \$forever (br \$forever)) (i64.const 0)"), WasmPlugin.Limits(timeoutMs = 300))
        val t0 = System.currentTimeMillis()
        assertFailsWith<WasmPlugin.TimedOut> { p.run(ByteArray(0)) }
        assertTrue(System.currentTimeMillis() - t0 < 3_000, "stopped promptly")
    }

    /** Hand-assembled infinite-loop plugin; the same bytes are used on Android to test stopping a runaway WebView. */
    private val runaway = intArrayOf(0x00,0x61,0x73,0x6d,0x01,0x00,0x00,0x00, 0x01,0x0c,0x02,0x60,0x01,0x7f,0x01,0x7f,0x60,0x02,0x7f,0x7f,0x01,0x7e, 0x03,0x03,0x02,0x00,0x01, 0x05,0x04,0x01,0x01,0x01,0x01, 0x07,0x18,0x03,0x06,0x6d,0x65,0x6d,0x6f,0x72,0x79,0x02,0x00,0x05,0x61,0x6c,0x6c,0x6f,0x63,0x00,0x00,0x03,0x72,0x75,0x6e,0x00,0x01, 0x0a,0x11,0x02,0x05,0x00,0x41,0x80,0x08,0x0b,0x09,0x00,0x03,0x40,0x0c,0x00,0x0b,0x42,0x00,0x0b).map { it.toByte() }.toByteArray()

    @Test
    fun handAssembledRunawayPlugin_isValid_andIsStopped(): Unit = runBlocking {
        assertFailsWith<WasmPlugin.TimedOut> { WasmPlugin(runaway, WasmPlugin.Limits(timeoutMs = 200)).run(ByteArray(0)) }
    }

    @Test
    fun memoryBomb_cannotGrowPastTheCap(): Unit = runBlocking {
        // Tries to grow by 100 pages (6.4 MiB) with a 16-page cap: grow returns -1, then writing there traps.
        val bomb = plugin("""
            (if (i32.eq (memory.grow (i32.const 100)) (i32.const -1)) (then (unreachable)))
            (i64.const 0)
        """)
        assertFailsWith<WasmPlugin.Crashed> { WasmPlugin(bomb, WasmPlugin.Limits(maxMemoryPages = 16)).run(ByteArray(0)) }
        // A plugin that wants more memory up front than allowed is refused outright.
        assertFailsWith<WasmPlugin.Rejected> { WasmPlugin(plugin("(i64.const 0)", memory = "64"), WasmPlugin.Limits(maxMemoryPages = 16)) }
    }

    @Test
    fun outOfBoundsAccess_trapsInsteadOfTouchingTheHost(): Unit = runBlocking {
        val oob = plugin("(drop (i32.load (i32.const 0x7FFFFFF0))) (i64.const 0)")
        assertFailsWith<WasmPlugin.Crashed> { WasmPlugin(oob).run(ByteArray(0)) }
        val lies = plugin("(i64.const 0x00000000_7FFFFFFF)") // claims a 2 GB output
        assertFailsWith<WasmPlugin.Rejected> { WasmPlugin(lies).run(ByteArray(0)) }
    }

    @Test
    fun aFractalJobRunsAcrossPhonesThatHaveThePluginInstalled() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 20, latencyJitterMs = 5))
        val secret = MeshSecret("482913")
        val c = Coordinator(net.node("C"), backgroundScope, secret, MeshConfig(), clock, "fake")
        val kind = "plugin.mandelbrot"
        val plugin = WasmPlugin(mandelbrotWasm)
        // The plugin's own time limit uses real time; inside virtual-time tests run it without one.
        val ex = mapOf(kind to TaskExecutor { plugin.runBlocking(it) })
        for (name in listOf("A", "B")) {
            Worker(net.node(name), backgroundScope, secret,
                { Capabilities(4, 4096, false, false, 80, false, "fake", ex.keys.toList()) }, ex, clock = clock).start()
        }
        Worker(net.node("NO_PLUGIN"), backgroundScope, secret,
            { Capabilities(4, 4096, false, false, 80, false, "fake", emptyList()) }, emptyMap(), clock = clock).start()
        c.start()
        advanceTimeBy(1_000)
        val tiles = Mandelbrot.tiles(160, 120, 4, 2, maxIter = 300)
        val r = async { c.run(MeshJob("plug", kind, tiles.map(Mandelbrot::pluginInput))) }
        advanceTimeBy(20_000)
        assertContentEquals(Mandelbrot.assemble(tiles, tiles.map(Mandelbrot::render)), Mandelbrot.assemble(tiles, r.await()))
        val by = c.tasksCompletedBy().mapKeys { c.nameOf(it.key) }
        assertTrue("NO_PLUGIN" !in by && by.keys.containsAll(listOf("A", "B")), "only phones with the plugin ran it: $by")
    }

    @Test
    fun signedPackage_survivesTheTrip_andAnyTamperingIsCaught() {
        val publisher = PluginPackage.newPublisherKeys()
        val pkg = PluginPackage.sign("mandelbrot", "Fractal tiles", 1, "Renders Mandelbrot tiles", mandelbrotWasm, publisher.private, publisher.public)
        val trusted = setOf(pkg.publisherFingerprint)
        val received = PluginPackage.decode(pkg.encode())
        received.verify(trusted) // passes
        assertEquals("plugin.mandelbrot", received.manifest.kind)
        WasmPlugin(received.wasm) // and the code itself passes the sandbox checks

        // A phone in the middle swaps the code: the hash no longer matches the manifest.
        val evil = mandelbrotWasm.copyOf().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }
        assertFailsWith<PluginPackage.Invalid> { PluginPackage(received.manifest, received.publisherKey, received.signature, evil).verify(trusted) }
        // ...and also fixes up the hash in the manifest: now the signature fails.
        val fixed = received.manifest.copy(wasmSha256 = PluginPackage.sha256Hex(evil))
        assertFailsWith<PluginPackage.Invalid> { PluginPackage(fixed, received.publisherKey, received.signature, evil).verify(trusted) }
        // ...or re-signs everything with its own key: valid signature, but not a publisher this phone trusts.
        val mallory = PluginPackage.newPublisherKeys()
        val resigned = PluginPackage.sign("mandelbrot", "Fractal tiles", 1, "Renders Mandelbrot tiles", evil, mallory.private, mallory.public)
        val e = assertFailsWith<PluginPackage.Invalid> { resigned.verify(trusted) }
        assertTrue("not trusted" in e.message!!)
        assertFailsWith<PluginPackage.Invalid> { PluginPackage.decode(byteArrayOf(0, 0, 0, 9, 1)) }
    }
}
