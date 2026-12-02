package dev.snh26.mesh.tools

import com.dylibso.chicory.wabt.Wat2Wasm
import dev.snh26.mesh.plugin.WasmPlugin
import java.io.File

/**
 * Compiles every plugins/<id>/plugin.wat to <out>/<id>.wasm (feature #5) and checks each one loads in the sandbox.
 * Run with: ./gradlew :mesh-core:buildPlugins
 */
fun main(args: Array<String>) {
    val (src, out) = args.map(::File)
    out.mkdirs()
    for (dir in src.listFiles().orEmpty().filter { File(it, "plugin.wat").isFile }.sortedBy { it.name }) {
        val wasm = Wat2Wasm.parse(File(dir, "plugin.wat"))
        WasmPlugin(wasm) // rejects it now if it asks for host access or lacks the required exports
        File(out, "${dir.name}.wasm").writeBytes(wasm)
        println("plugin ${dir.name}: ${wasm.size} bytes -> ${File(out, "${dir.name}.wasm")}")
    }
}
