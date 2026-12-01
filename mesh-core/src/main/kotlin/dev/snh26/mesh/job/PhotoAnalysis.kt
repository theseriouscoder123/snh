package dev.snh26.mesh.job

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Use case E: one task = one photo (JPEG bytes, downscaled by the requesting phone). The executing phone runs on-device
 * ML Kit image labelling + text recognition (Android side) and returns this result. Nothing leaves the group of phones.
 */
@Serializable
data class PhotoResult(
    val labels: List<PhotoLabel>,
    val text: String,
    /** Compute time on the executing phone, ms (both models). */
    val ms: Long,
    val error: String? = null,
)

@Serializable
data class PhotoLabel(val text: String, val confidence: Float)

object PhotoAnalysis {
    private val json = Json { ignoreUnknownKeys = true }

    fun job(id: String, jpegs: List<ByteArray>) = MeshJob(id, TaskKinds.LABEL, jpegs)

    fun encode(r: PhotoResult): ByteArray = json.encodeToString(PhotoResult.serializer(), r).encodeToByteArray()
    fun decode(b: ByteArray): PhotoResult = json.decodeFromString(PhotoResult.serializer(), b.decodeToString())

    /** Search the album: a photo matches if any label or its recognised text contains the query (case-insensitive). */
    fun matches(r: PhotoResult, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return r.labels.any { it.text.contains(q, ignoreCase = true) } || r.text.contains(q, ignoreCase = true)
    }
}
