package dev.snh26.mesh.job

/**
 * Feature #4: disaster photo triage. After the mesh has labelled a photo and read its text (PhotoAnalysis), these
 * fixed, explainable rules sort it into a priority so responders look at the worst photos first:
 *
 * - URGENT: a distress word is written in the photo (HELP, SOS, TRAPPED, ...), or a hazard with people in it.
 * - HIGH: a hazard (fire, smoke, flood, rubble, ...) or a warning sign (DANGER, ROAD CLOSED, ...).
 * - NORMAL: nothing found.
 *
 * Why rules and not another model: every decision can be explained in one line ("Fire, people visible"), runs in
 * microseconds on any phone, and is tested here on the JVM. Limits: it only knows what ML Kit's general labels and
 * the text recogniser report, so a hazard ML Kit doesn't label is missed (the reason says what was matched).
 */
object Triage {
    enum class Priority { URGENT, HIGH, NORMAL }

    data class Tag(val priority: Priority, val reasons: List<String>)

    // ML Kit's default labeller has ~400 general labels; these are the hazard-looking ones (lower case).
    private val hazardLabels = mapOf(
        "fire" to "Fire", "flame" to "Fire", "bonfire" to "Fire", "smoke" to "Smoke", "explosion" to "Explosion",
        "flood" to "Flood", "rubble" to "Rubble", "debris" to "Debris", "ruins" to "Ruins", "wreck" to "Wreckage",
        "storm" to "Storm", "landslide" to "Landslide",
    )
    private val peopleLabels = setOf("person", "people", "crowd", "child", "baby", "team")

    // Matched as whole words in the recognised text, case-insensitive.
    private val distressWords = listOf("help", "sos", "trapped", "injured", "rescue", "bachao", "madad")
    private val warningWords = listOf("danger", "road closed", "no entry", "flood", "evacuate", "warning", "fire")

    /** [facesBlurred] = faces the sending phone found (and blurred) in this photo before it went on the radio. */
    fun tag(r: PhotoResult, facesBlurred: Int = 0): Tag {
        val labels = r.labels.map { it.text.lowercase() }
        val hazards = labels.mapNotNull { hazardLabels[it] }.distinct()
        val people = facesBlurred > 0 || labels.any { it in peopleLabels }
        val distress = distressWords.filter { word(r.text, it) }
        val warnings = warningWords.filter { word(r.text, it) }

        val reasons = buildList {
            addAll(hazards)
            distress.forEach { add("\"${it.uppercase()}\" written") }
            warnings.forEach { add("\"${it.uppercase()}\" sign") }
            if (people && (hazards.isNotEmpty() || distress.isNotEmpty() || warnings.isNotEmpty())) {
                add(if (facesBlurred > 0) "${plural(facesBlurred, "person", "people")} visible" else "people visible")
            }
        }
        val priority = when {
            distress.isNotEmpty() -> Priority.URGENT
            hazards.isNotEmpty() && people -> Priority.URGENT
            hazards.isNotEmpty() || warnings.isNotEmpty() -> Priority.HIGH
            else -> Priority.NORMAL
        }
        return Tag(priority, reasons)
    }

    /**
     * A short plain-text report to send out (SMS / messaging) once any phone has signal. Photos are referred to by
     * number only: no images, no faces, no location are included. [results] = (photo number from 1, result, faces).
     */
    fun report(results: List<Triple<Int, PhotoResult, Int>>, header: String = "Photo triage"): String {
        val tagged = results.map { (n, r, f) -> Triple(n, r, tag(r, f)) }
        return buildString {
            append("$header: ${plural(results.size, "photo", "photos")}\n")
            for (p in listOf(Priority.URGENT, Priority.HIGH)) {
                val rows = tagged.filter { it.third.priority == p }
                if (rows.isEmpty()) continue
                append("\n${p.name} (${rows.size})\n")
                rows.forEach { (n, _, t) -> append("- Photo $n: ${t.reasons.joinToString(", ")}\n") }
            }
            val other = tagged.count { it.third.priority == Priority.NORMAL }
            if (other > 0) append("\nNothing found in ${plural(other, "photo", "photos")}\n")
            val faces = results.sumOf { it.third }
            if (faces > 0) append("\n${plural(faces, "face", "faces")} blurred on the sending phone. No photos attached.\n")
        }.trimEnd()
    }

    private fun word(text: String, w: String) =
        Regex("(?<![\\p{L}\\p{N}])${Regex.escape(w)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(text)

    private fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
}
