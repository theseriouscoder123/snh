package dev.snh26.mesh.plugin

import com.dylibso.chicory.runtime.ChicoryInterruptedException
import com.dylibso.chicory.runtime.ImportValues
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.wasm.ChicoryException
import com.dylibso.chicory.wasm.Parser
import com.dylibso.chicory.wasm.WasmModule
import com.dylibso.chicory.wasm.types.MemoryLimits
import dev.snh26.mesh.job.TaskExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout

/**
 * Feature #5 (spike): a WebAssembly plugin running in a sandbox (Chicory, a pure-Java WebAssembly interpreter).
 *
 * Why it's safe to run code that came from another phone:
 * - No imports at all. A plugin gets nothing from the host: no files, network, clock, sensors or Android APIs. It can
 *   only compute on the bytes we hand it. A module that asks for any import is rejected before it runs.
 * - Memory is capped ([Limits.maxMemoryPages]); growing past it fails inside the plugin.
 * - Time is capped ([Limits.timeoutMs]); a plugin stuck in a loop is interrupted.
 * - Output is capped, and every run gets a fresh instance, so one task can't leave state behind for the next.
 *
 * Calling convention (bytes in, bytes out). The plugin exports:
 *   memory              its linear memory
 *   alloc(len) -> ptr   reserve len bytes, return their address
 *   run(ptr, len) -> i64  process the input at ptr; return (outPtr << 32) | outLen
 */
class WasmPlugin(wasm: ByteArray, private val limits: Limits = Limits()) {
    data class Limits(
        /** 64 KiB pages: 256 = 16 MiB. */
        val maxMemoryPages: Int = 256,
        val timeoutMs: Long = 10_000,
        val maxOutputBytes: Int = 8 * 1024 * 1024,
    )

    class Rejected(message: String) : Exception(message)
    class TimedOut(ms: Long) : Exception("plugin ran longer than $ms ms and was stopped")
    /** The plugin trapped (e.g. touched memory outside its own, or hit `unreachable`). Only that task fails. */
    class Crashed(message: String?) : Exception("plugin crashed: $message")

    private val module: WasmModule = try {
        Parser.parse(wasm) // also validates the module
    } catch (e: ChicoryException) {
        throw Rejected("not a valid WebAssembly module: ${e.message}")
    }
    private val memoryLimits: MemoryLimits

    init {
        val imports = module.importSection().stream().map { "${it.module()}.${it.name()}" }.toList()
        if (imports.isNotEmpty()) throw Rejected("plugin asks for host access (${imports.joinToString()}); plugins get none")
        val exports = module.exportSection().let { s -> (0 until s.exportCount()).map { s.getExport(it).name() }.toSet() }
        val missing = listOf("memory", "alloc", "run").filter { it !in exports }
        if (missing.isNotEmpty()) throw Rejected("plugin is missing exports: ${missing.joinToString()}")
        val declared = module.memorySection().get().getMemory(0).limits()
        if (declared.initialPages() > limits.maxMemoryPages) throw Rejected("plugin wants ${declared.initialPages()} memory pages; limit is ${limits.maxMemoryPages}")
        // The plugin must promise a maximum within the cap: on Android the WebView runs it and can't cap memory itself,
        // but it does enforce the maximum the module declares.
        if (declared.maximumPages() > limits.maxMemoryPages) throw Rejected("plugin must declare a memory maximum of at most ${limits.maxMemoryPages} pages")
        memoryLimits = MemoryLimits(declared.initialPages(), minOf(declared.maximumPages(), limits.maxMemoryPages))
    }

    /** Runs the plugin once on [input]. Throws on a trap (e.g. out-of-bounds), timeout or oversized output. */
    suspend fun run(input: ByteArray): ByteArray = try {
        withTimeout(limits.timeoutMs) {
            // runInterruptible: on timeout the thread is interrupted and Chicory stops with ChicoryInterruptedException.
            runInterruptible(Dispatchers.Default) { runBlocking(input) }
        }
    } catch (e: ChicoryInterruptedException) {
        Thread.interrupted() // don't leave a pooled thread marked as interrupted
        throw TimedOut(limits.timeoutMs)
    } catch (e: TimeoutCancellationException) {
        throw TimedOut(limits.timeoutMs)
    }

    /** Same as [run] without the time limit (the caller must provide one). */
    fun runBlocking(input: ByteArray): ByteArray = try {
        runOnce(input)
    } catch (e: ChicoryInterruptedException) {
        throw e
    } catch (e: ChicoryException) {
        throw Crashed(e.message)
    }

    private fun runOnce(input: ByteArray): ByteArray {
        val instance = Instance.builder(module)
            .withImportValues(ImportValues.empty())
            .withMemoryLimits(memoryLimits)
            .build()
        val ptr = instance.export("alloc").apply(input.size.toLong())[0].toInt()
        instance.memory().write(ptr, input)
        val packed = instance.export("run").apply(ptr.toLong(), input.size.toLong())[0]
        val outPtr = (packed ushr 32).toInt()
        val outLen = (packed and 0xFFFF_FFFFL).toInt()
        if (outLen < 0 || outLen > limits.maxOutputBytes) throw Rejected("plugin output too large ($outLen bytes)")
        return instance.memory().readBytes(outPtr, outLen)
    }

    /** As a mesh task executor: a phone with this plugin installed advertises its kind and runs its tasks. */
    fun executor() = TaskExecutor { run(it) }
}
