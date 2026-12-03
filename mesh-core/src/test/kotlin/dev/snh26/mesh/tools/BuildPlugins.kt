package dev.snh26.mesh.tools

import com.dylibso.chicory.wabt.Wat2Wasm
import dev.snh26.mesh.plugin.WasmPlugin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Compiles every plugins/<id>/plugin.wat to <out>/<id>.wasm and copies plugins/<id>/plugin.json (name, version,
 * description) to <out>/<id>.json (feature #5). Each plugin must load in the sandbox, except the security demos marked
 * "unsafeDemo", which are meant to be rejected or stopped on the phones.
 * Run with: ./gradlew :mesh-core:buildPlugins
 */
fun main(args: Array<String>) {
    val (src, out) = args.map(::File)
    out.mkdirs()
    for (dir in src.listFiles().orEmpty().filter { File(it, "plugin.wat").isFile }.sortedBy { it.name }) {
        val meta = File(dir, "plugin.json").readText()
        val unsafeDemo = Json.parseToJsonElement(meta).jsonObject["unsafeDemo"]?.jsonPrimitive?.boolean == true
        val wasm = Wat2Wasm.parse(File(dir, "plugin.wat"))
        if (!unsafeDemo) WasmPlugin(wasm) // rejects it now if it asks for host access or lacks the required exports
        File(out, "${dir.name}.wasm").writeBytes(wasm)
        File(out, "${dir.name}.json").writeText(meta)
        println("plugin ${dir.name}: ${wasm.size} bytes${if (unsafeDemo) " (security demo)" else ""} -> ${File(out, "${dir.name}.wasm")}")
    }
}
