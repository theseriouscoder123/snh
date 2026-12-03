package dev.snh26.devicemesh.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.plugin.PluginPackage
import dev.snh26.mesh.plugin.WasmPlugin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Feature #5 spike: how fast can a WebAssembly plugin run on THIS phone? Renders the same fractal tile three ways and
 * checks each output is byte-identical to the built-in Kotlin renderer:
 *   kotlin   built-in renderer (ART, compiled ahead of time)
 *   chicory  pure-Java WebAssembly interpreter (mesh-core's WasmPlugin)
 *   webview  the phone's WebView JavaScript engine, which compiles WebAssembly to machine code
 */
object WasmBench {
    /** Hand-assembled plugin whose run() loops forever (same bytes as in mesh-core's PluginTest). */
    private val RUNAWAY = intArrayOf(0x00,0x61,0x73,0x6d,0x01,0x00,0x00,0x00, 0x01,0x0c,0x02,0x60,0x01,0x7f,0x01,0x7f,0x60,0x02,0x7f,0x7f,0x01,0x7e, 0x03,0x03,0x02,0x00,0x01, 0x05,0x04,0x01,0x01,0x01,0x01, 0x07,0x18,0x03,0x06,0x6d,0x65,0x6d,0x6f,0x72,0x79,0x02,0x00,0x05,0x61,0x6c,0x6c,0x6f,0x63,0x00,0x00,0x03,0x72,0x75,0x6e,0x00,0x01, 0x0a,0x11,0x02,0x05,0x00,0x41,0x80,0x08,0x0b,0x09,0x00,0x03,0x40,0x0c,0x00,0x0b,0x42,0x00,0x0b).map { it.toByte() }.toByteArray()

    suspend fun run(ctx: Context, bench: (String, Long, String) -> Unit, log: (String) -> Unit) {
        val wasm = ctx.assets.open("plugins/mandelbrot.wasm").use { it.readBytes() }
        val tile = Mandelbrot.tiles(100, 75, 1, 1, maxIter = 1_000)[0]
        val input = Mandelbrot.pluginInput(tile)
        val extra = "pixels=${tile.w * tile.h} max_iter=${tile.maxIter}"
        fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

        val expected = withContext(Dispatchers.Default) {
            repeat(3) { Mandelbrot.render(tile) }
            Mandelbrot.render(tile)
        }
        val kotlinMs = withContext(Dispatchers.Default) {
            (1..5).minOf { val t0 = System.nanoTime(); Mandelbrot.render(tile); ms(t0) }
        }
        bench("wasm_tile_ms", kotlinMs, "runtime=kotlin $extra")

        val chicory = WasmPlugin(wasm, WasmPlugin.Limits(timeoutMs = 300_000))
        var chicoryOut = ByteArray(0)
        val chicoryMs = (1..2).minOf { val t0 = System.nanoTime(); chicoryOut = chicory.run(input); ms(t0) }
        bench("wasm_tile_ms", chicoryMs, "runtime=chicory $extra same=${chicoryOut.contentEquals(expected)}")

        val web = WebViewWasm(ctx)
        try {
            web.load(wasm)
            var webOut = ByteArray(0)
            var computeMs = 0L
            val webMs = (1..5).minOf {
                val t0 = System.nanoTime()
                val (out, c) = web.run(input)
                webOut = out
                computeMs = c
                ms(t0)
            }
            bench("wasm_tile_ms", webMs, "runtime=webview $extra compute_ms=$computeMs same=${webOut.contentEquals(expected)}")
        } catch (e: Exception) {
            log("MESH wasm_webview_failed error=${e.message}")
        } finally {
            web.close()
        }

        // Signed package on this phone's own crypto provider: sign, encode, decode, verify.
        try {
            val t0 = System.nanoTime()
            val keys = PluginPackage.newPublisherKeys()
            val pkg = PluginPackage.decode(PluginPackage.sign("mandelbrot", "Fractal tiles", 1, "spike", wasm, keys.private, keys.public).encode())
            pkg.verify(setOf(pkg.publisherFingerprint))
            bench("wasm_sign_verify_ms", ms(t0), "alg=SHA256withECDSA-P256 ok=true")
        } catch (e: Exception) {
            log("MESH wasm_sign_verify_failed error=${e.message}")
        }

        // Sandbox check: a plugin stuck in a loop. The WebView can't interrupt it, so we kill its renderer process.
        val stuck = WebViewWasm(ctx, timeoutMs = 2_000)
        try {
            stuck.load(RUNAWAY)
            val t0 = System.nanoTime()
            val outcome = try { stuck.run(ByteArray(0)); "finished?!" } catch (e: Exception) { e.message ?: "stopped" }
            bench("wasm_runaway_stopped_ms", ms(t0), "runtime=webview outcome=${outcome.replace(' ', '_')}")
        } catch (e: Exception) {
            log("MESH wasm_runaway_check_failed error=${e.message}")
        } finally {
            stuck.close()
        }
    }
}

/**
 * Runs a WebAssembly plugin in an off-screen WebView. Locked down: no network, no file or content access, and the
 * plugin is instantiated with NO imports (same rule as WasmPlugin), so it can only compute on the bytes it's given.
 * Limitation found in the spike: a plugin stuck in a loop can't be interrupted here, only the whole WebView destroyed.
 */
class WebViewWasm(private val ctx: Context, private val timeoutMs: Long = 120_000) {
    @Volatile private var view: WebView? = null
    private val calls = ConcurrentHashMap<Int, CompletableDeferred<Pair<ByteArray, Long>>>()
    private val seq = AtomicInteger()

    inner class Bridge {
        @JavascriptInterface fun done(id: Int, b64: String, ms: Double) {
            calls.remove(id)?.complete(Base64.decode(b64, Base64.NO_WRAP) to ms.toLong())
        }
        @JavascriptInterface fun fail(id: Int, message: String) {
            calls.remove(id)?.completeExceptionally(IllegalStateException(message))
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    suspend fun load(wasm: ByteArray) {
        val ready = CompletableDeferred<Pair<ByteArray, Long>>()
        calls[0] = ready
        withContext(Dispatchers.Main) {
            val v = WebView(ctx)
            v.settings.javaScriptEnabled = true
            v.settings.blockNetworkLoads = true
            v.settings.allowFileAccess = false
            v.settings.allowContentAccess = false
            v.addJavascriptInterface(Bridge(), "Host")
            // We kill the renderer on purpose to stop a runaway plugin. Saying we handled it keeps Android from
            // closing the whole app; the dead WebView is simply dropped.
            v.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    calls.values.forEach { it.completeExceptionally(IllegalStateException("plugin sandbox stopped")) }
                    calls.clear()
                    if (this@WebViewWasm.view === view) this@WebViewWasm.view = null
                    view.destroy()
                    return true
                }
            }
            v.loadDataWithBaseURL(null, PAGE.replace("%WASM%", Base64.encodeToString(wasm, Base64.NO_WRAP)), "text/html", "utf-8", null)
            view = v
        }
        withTimeout(15_000) { ready.await() }
    }

    /** Returns (output, compute time inside the WebView in ms). */
    suspend fun run(input: ByteArray): Pair<ByteArray, Long> {
        val id = seq.incrementAndGet()
        val d = CompletableDeferred<Pair<ByteArray, Long>>()
        calls[id] = d
        val b64 = Base64.encodeToString(input, Base64.NO_WRAP)
        withContext(Dispatchers.Main) { view?.evaluateJavascript("runPlugin($id, '$b64')", null) }
        return try {
            withTimeout(timeoutMs) { d.await() }
        } catch (e: TimeoutCancellationException) {
            calls.remove(id)
            // A WebView can't interrupt running code, but (Android 10+) we can kill its separate renderer process.
            val killed = withContext(Dispatchers.Main) {
                if (Build.VERSION.SDK_INT >= 29) view?.webViewRenderProcess?.terminate() == true else false
            }
            throw IllegalStateException(if (killed) "plugin timed out; renderer killed" else "plugin timed out; could not stop it")
        }
    }

    suspend fun close() = withContext(Dispatchers.Main) { view?.destroy(); view = null }

    /** False once closed, or after its renderer was killed (a runaway plugin): then a new one is needed. */
    val alive: Boolean get() = view != null

    /** Same as [close], from any thread without waiting. */
    fun closeLater() {
        val v = view ?: return
        view = null
        android.os.Handler(android.os.Looper.getMainLooper()).post { v.destroy() }
    }

    private companion object {
        const val PAGE = """<html><body><script>
const b = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
let mod = null;
try {
  mod = new WebAssembly.Module(b('%WASM%'));
  if (WebAssembly.Module.imports(mod).length > 0) throw 'plugin asks for imports';
  Host.done(0, '', 0);
} catch (e) { Host.fail(0, String(e)); }
function runPlugin(id, input64) {
  try {
    const input = b(input64);
    const t0 = performance.now();
    const e = new WebAssembly.Instance(mod, {}).exports;   // no imports: nothing from the host
    const p = e.alloc(input.length);
    new Uint8Array(e.memory.buffer, p, input.length).set(input);
    const packed = e.run(p, input.length);                  // i64 arrives as a BigInt
    const out = new Uint8Array(e.memory.buffer, Number(packed >> 32n), Number(packed & 0xffffffffn));
    const ms = performance.now() - t0;
    let s = '';
    for (let i = 0; i < out.length; i += 0x8000) s += String.fromCharCode.apply(null, out.subarray(i, i + 0x8000));
    Host.done(id, btoa(s), ms);
  } catch (err) { Host.fail(id, String(err)); }
}
</script></body></html>"""
    }
}
