package dev.snh26.devicemesh.engine

import dev.snh26.mesh.hop.HopHeader
import dev.snh26.mesh.hop.HopKinds
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Group chat and file sharing over the multi-hop layer (mesh-core hop): what this phone sent and received this session,
 * with how many hops each message travelled. Received files are saved in the app's own storage; the user opens or
 * shares them from the chat. Nothing here is logged (only sizes and hop counts).
 */
class GroupChat(private val dir: File) {
    private val items = ArrayDeque<JSONObject>()

    fun clear() = synchronized(items) {
        items.clear()
        dir.listFiles()?.forEach { it.delete() } // data minimisation: last session's files go with it
    }

    /** A packet for this phone. Returns true if it was a chat message or a file. */
    fun receive(h: HopHeader, payload: ByteArray, hops: Int): Boolean = when (h.kind) {
        HopKinds.CHAT -> { add(h, hops, mine = false, text = payload.decodeToString().take(MAX_TEXT)); true }
        HopKinds.FILE -> {
            if (payload.size <= MAX_FILE_BYTES) {
                dir.mkdirs()
                val f = File(dir, "${h.id.takeLast(10)}-${safeName(h.meta["name"])}").apply { writeBytes(payload) }
                add(h, hops, mine = false, file = f, size = payload.size.toLong())
            }
            true
        }
        else -> false
    }

    fun sent(h: HopHeader, text: String? = null, file: File? = null, size: Long = 0) =
        add(h, 0, mine = true, text = text, file = file, size = size)

    private fun add(h: HopHeader, hops: Int, mine: Boolean, text: String? = null, file: File? = null, size: Long = 0) {
        val o = JSONObject().put("id", h.id).put("from", h.origin).put("kind", h.kind).put("hops", hops).put("mine", mine)
            .put("at", h.at).put("path", JSONArray(h.path))
        text?.let { o.put("text", it) }
        file?.let {
            o.put("file", JSONObject().put("name", h.meta["name"] ?: it.name).put("mime", h.meta["mime"] ?: "application/octet-stream")
                .put("size", size).put("path", it.path))
        }
        synchronized(items) {
            items.addLast(o)
            while (items.size > MAX_ITEMS) items.removeFirst()
        }
    }

    fun json(): JSONArray = synchronized(items) { JSONArray(items.toList()) }

    companion object {
        /** Big enough for photos and documents, small enough to pass through a few phones in reasonable time. */
        const val MAX_FILE_BYTES = 8 * 1024 * 1024
        const val MAX_TEXT = 2_000
        const val MAX_ITEMS = 200

        /** A received file name, made safe for the file system (another phone chose it). */
        fun safeName(name: String?): String =
            (name ?: "file").replace(Regex("[^A-Za-z0-9._ -]"), "_").trim('.', ' ').take(80).ifEmpty { "file" }
    }
}
