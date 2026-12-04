package dev.snh26.mesh

import dev.snh26.mesh.job.PhotoLabel
import dev.snh26.mesh.job.PhotoResult
import dev.snh26.mesh.job.Triage
import dev.snh26.mesh.job.Triage.Priority
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TriageTest {
    private fun photo(vararg labels: String, text: String = "") =
        PhotoResult(labels.map { PhotoLabel(it, 0.8f) }, text, ms = 100)

    @Test
    fun nothingFoundIsNormal() {
        val t = Triage.tag(photo("Sky", "Tree", "Car"))
        assertEquals(Priority.NORMAL, t.priority)
        assertTrue(t.reasons.isEmpty())
    }

    @Test
    fun hazardAloneIsHighAndWithPeopleIsUrgent() {
        assertEquals(Priority.HIGH, Triage.tag(photo("Smoke", "Building")).priority)
        val withFaces = Triage.tag(photo("Smoke"), facesBlurred = 2)
        assertEquals(Priority.URGENT, withFaces.priority)
        assertEquals(listOf("Smoke", "2 people visible"), withFaces.reasons)
        assertEquals(Priority.URGENT, Triage.tag(photo("Flood", "Crowd")).priority)
    }

    @Test
    fun distressWordsAreUrgentAndMatchWholeWordsOnly() {
        val sos = Triage.tag(photo("Wall", text = "Please HELP\n3 inside"))
        assertEquals(Priority.URGENT, sos.priority)
        assertEquals(listOf("\"HELP\" written"), sos.reasons)
        // "helpline" and "Sosa" must not count as HELP / SOS.
        assertEquals(Priority.NORMAL, Triage.tag(photo(text = "Helpline 1077, Sosa road")).priority)
    }

    @Test
    fun warningSignIsHigh() {
        val t = Triage.tag(photo("Road", text = "ROAD CLOSED ahead"))
        assertEquals(Priority.HIGH, t.priority)
        assertEquals(listOf("\"ROAD CLOSED\" sign"), t.reasons)
    }

    @Test
    fun peopleWithoutHazardStayNormal() {
        // Faces alone (a family photo) are not an emergency; they are still blurred.
        assertEquals(Priority.NORMAL, Triage.tag(photo("Smile"), facesBlurred = 3).priority)
    }

    @Test
    fun reportGroupsByPriorityAndHasNoPhotoData() {
        val report = Triage.report(
            listOf(
                Triple(1, photo("Fire"), 1),
                Triple(2, photo("Sky"), 0),
                Triple(3, photo(text = "SOS"), 0),
                Triple(4, photo("Rubble"), 0),
            ),
        )
        assertEquals(
            """
            Photo triage: 4 photos

            URGENT (2)
            - Photo 1: Fire, 1 person visible
            - Photo 3: "SOS" written

            HIGH (1)
            - Photo 4: Rubble

            Nothing found in 1 photo

            1 face blurred on the sending phone. No photos attached.
            """.trimIndent(),
            report,
        )
        assertFalse(report.contains("ms"))
    }
}
