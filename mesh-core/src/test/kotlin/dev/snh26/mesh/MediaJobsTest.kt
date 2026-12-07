package dev.snh26.mesh

import dev.snh26.mesh.job.PhotoShrink
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.job.Transcribe
import dev.snh26.mesh.job.VideoShrink
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Photo shrink, long-recording transcription and video shrink: the pure parts, plus a shared-out run. env=fake. */
class MediaJobsTest {
    private val key = MeshSecret("482913")
    private fun caps(vararg kinds: String) =
        Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "fake", kinds = kinds.toList())

    @Test
    fun photoShrink_sizeAndDecodeStep() {
        assertEquals(1600 to 1200, PhotoShrink.targetSize(4000, 3000, 1600))
        assertEquals(900 to 1600, PhotoShrink.targetSize(2250, 4000, 1600))
        assertEquals(800 to 600, PhotoShrink.targetSize(800, 600, 1600), "never enlarged")
        assertEquals(2, PhotoShrink.sampleSize(4000, 3000, 1600)) // 2000 px is still ≥ 1600; 1000 would not be
        assertEquals(1, PhotoShrink.sampleSize(2000, 1500, 1600))
        val (req, body) = PhotoShrink.readTask(PhotoShrink.task(PhotoShrink.Request(1600, 80, rotation = 90, blurFaces = true), byteArrayOf(1, 2, 3)))
        assertEquals(PhotoShrink.Request(1600, 80, 90, true), req)
        assertContentEquals(byteArrayOf(1, 2, 3), body)
    }

    @Test
    fun transcribe_cutsAtTheQuietMomentNearEachTarget() {
        val rate = 1_000 // 1 kHz keeps the test small; the logic is the same at 16 kHz
        val loud = ShortArray(90_000) { if (it % 2 == 0) 8_000 else -8_000 }
        // Quiet stretches at 28.5 s and 61 s: the cuts should land there, not at exactly 30 s and 60 s.
        for (i in 28_400 until 28_700) loud[i] = 0
        for (i in 60_900 until 61_200) loud[i] = 0
        val cuts = Transcribe.cuts(loud, rate, targetMs = 30_000, searchMs = 4_000, windowMs = 100)
        assertEquals(0, cuts.first())
        assertEquals(loud.size, cuts.last())
        assertEquals(4, cuts.size, "three pieces: $cuts")
        assertTrue(cuts[1] in 28_400..28_700, "first cut in the first quiet stretch: ${cuts[1]}")
        assertTrue(cuts[2] in 60_900..61_200, "second cut in the second quiet stretch: ${cuts[2]}")
    }

    @Test
    fun transcribe_downmixAndResample_andTranscriptOrder() {
        val stereo48k = ShortArray(48_000 * 2) { if (it % 2 == 0) 1000 else 3000 } // 1 s, L=1000 R=3000
        val d = Transcribe.Downsampler(channels = 2, rate = 48_000)
        // Fed in two uneven pieces of whole frames, as a decoder hands them over.
        d.push(stereo48k.copyOfRange(0, 1_002))
        d.push(stereo48k.copyOfRange(1_002, stereo48k.size))
        val mono = d.result()
        assertEquals(16_000, mono.size)
        assertTrue(mono.all { it.toInt() == 2000 })
        val text = Transcribe.transcript(listOf(
            Transcribe.Piece(30_000, text = "second part"), Transcribe.Piece(0, text = "first part"), Transcribe.Piece(60_000, text = " "),
        ))
        assertEquals("[00:00] first part\n\n[00:30] second part", text)
        assertEquals("1:01:05", Transcribe.clock(3_665_000))
    }

    @Test
    fun videoShrink_planKeepsWholeGopsAndEveryFrame() {
        // 10 GOPs of 30 frames.
        val keys = List(10) { it * 30 }
        val segs = VideoShrink.plan(keys, 300, segments = 4)
        assertEquals(4, segs.size)
        assertEquals(0, segs.first().first)
        assertEquals(299, segs.last().last)
        for (i in 1 until segs.size) assertEquals(segs[i - 1].last + 1, segs[i].first, "no gap, no overlap")
        assertTrue(segs.all { it.first in keys }, "every segment starts on a keyframe")
        assertEquals(10, VideoShrink.plan(keys, 300, segments = 50).size, "never more segments than GOPs")
        assertEquals(1920 * 1080 * 30 / 10, VideoShrink.bitrate(1920, 1080, 30))
    }

    @Test
    fun transcriptionPiecesGoOnlyToPhonesWithTheModel_andComeBackInOrder() = runTest {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock)
        val c = Coordinator(net.node("C"), backgroundScope, key, clock = clock, env = "fake")
        val kind = Transcribe.kind("en")
        // Stands in for the speech model: 20 s of work per piece, "hears" the piece's start time.
        val fake = TaskExecutor { b ->
            val (req, _) = Transcribe.readTask(b)
            delay(20_000)
            Transcribe.encode(Transcribe.Piece(req.startMs, text = "piece at ${req.startMs}", ms = 20_000))
        }
        val withModel = listOf("A", "B", "D").map { n ->
            Worker(net.node(n), backgroundScope, key, { caps(TaskKinds.HASH, kind) }, mapOf(kind to fake), clock = clock)
        }
        val without = Worker(net.node("N"), backgroundScope, key, { caps(TaskKinds.HASH) }, mapOf(kind to fake), clock = clock)
        c.start(); withModel.forEach { it.start() }; without.start()

        val pieces = 6
        val t0 = testScheduler.currentTime
        val job = dev.snh26.mesh.job.MeshJob("t", kind, List(pieces) { i -> Transcribe.task(Transcribe.Request("en", i * 30_000L), ByteArray(64)) })
        val out = c.run(job).map(Transcribe::decode)
        val ms = testScheduler.currentTime - t0
        assertEquals(List(pieces) { "piece at ${it * 30_000}" }, out.map { it.text })
        assertEquals(0, without.tasksExecuted)
        assertTrue(ms < pieces * 20_000 / 2, "three phones took $ms ms of virtual time for $pieces × 20 s pieces")
    }
}
