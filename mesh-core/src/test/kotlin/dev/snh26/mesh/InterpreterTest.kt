package dev.snh26.mesh

import dev.snh26.mesh.job.Interpreter
import dev.snh26.mesh.job.Interpreter.Direction
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Feature #2 on the JVM: the interpreter pipeline with a scripted "microphone", recogniser, translator and speaker on
 * separate fake phones. Proves the wiring, the per-phone routing, the overlap and the failure behaviour; the real audio
 * and ML run on Android. Virtual time, env=fake.
 */
class InterpreterTest {
    private val secret = MeshSecret("482913")
    private val phrases = listOf("paani kahan hai", "raasta band hai", "doctor ko bulao")
    private val dictionary = mapOf(
        "paani kahan hai" to "where is the water",
        "raasta band hai" to "the road is closed",
        "doctor ko bulao" to "call a doctor",
    )

    private fun caps(kinds: List<String>) =
        Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "fake", kinds = kinds)

    private class Rig(
        val net: FakeNetwork,
        val c: Coordinator,
        val spoken: MutableList<Pair<String, String>>, // (phone, text)
        val progress: MutableList<Triple<Int, Int, Long>>, // (sentence, stage, at)
        val clock: () -> Long,
    )

    /** MIC records (one scripted phrase per call, then silence), EAR recognises Hindi, TR translates, SPK/SPK2 speak. */
    private fun TestScope.rig(script: List<String> = phrases): Rig {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        val c = Coordinator(net.node("C"), backgroundScope, secret, MeshConfig(), clock, "fake")
        val spoken = mutableListOf<Pair<String, String>>()
        var next = 0
        val mic = Interpreter.listenExecutor({ _ ->
            delay(1_500) // someone talking
            (script.getOrNull(next++) ?: "").encodeToByteArray() // "audio" (scripted); empty = silence
        }, clock)
        val stt = Interpreter.sttExecutor({ pcm, _ -> delay(400); pcm.decodeToString() }, clock)
        val tr = Interpreter.translateExecutor({ text, _, _ -> delay(200); dictionary.getValue(text) }, clock)
        fun speaker(name: String) = Interpreter.speakExecutor({ text, _ -> delay(800); spoken += name to text }, clock)
        val phones: Map<String, Map<String, TaskExecutor>> = mapOf(
            "MIC" to mapOf(Interpreter.LISTEN to mic),
            "EAR" to mapOf(Interpreter.stt("hi") to stt),
            "TR" to mapOf(Interpreter.translate("hi", "en") to tr),
            "SPK" to mapOf(Interpreter.speak("en") to speaker("SPK")),
            "SPK2" to mapOf(Interpreter.speak("en") to speaker("SPK2")),
        )
        phones.forEach { (name, ex) ->
            Worker(net.node(name), backgroundScope, secret, { caps(ex.keys.toList()) }, ex, clock = clock).start()
        }
        c.start()
        return Rig(net, c, spoken, mutableListOf(), clock)
    }

    private fun Rig.interpreter(dir: Direction = Direction.HI_EN) =
        LiveInterpreter(c, dir, micPhone = "MIC", speakerPhone = "SPK") { sentence, stage, u, _ ->
            assertNull(u.error, "stage $stage failed: ${u.error}")
            progress += Triple(sentence, stage, clock())
        }

    @Test
    fun stageLayoutPinsTheAudioStagesAndNeverDuplicatesThem() {
        val st = Interpreter.stages(Direction.EN_HI, micPhone = "A", speakerPhone = "D")
        assertEquals(listOf("listen", "stt.en", "translate.en-hi", "speak.hi"), st.map { it.kind })
        assertEquals(listOf("A", null, null, "D"), st.map { it.pinTo })
        assertEquals(listOf(false, true, true, false), st.map { it.idempotent })
    }

    @Test
    fun audioFrameRoundTrips() {
        val u = Interpreter.Utterance("hi", "en", audioMs = 1200)
        val pcm = ByteArray(38_400) { it.toByte() }
        val (back, backPcm) = Interpreter.decodeAudio(Interpreter.encodeAudio(u, pcm))
        assertEquals(u, back)
        assertContentEquals(pcm, backPcm)
        assertEquals(1200, Interpreter.audioMs(pcm))
    }

    @Test
    fun speaksEachSentenceInOrder_eachStageOnItsOwnPhone_andListeningOverlapsTheRest() = runTest {
        val r = rig()
        advanceTimeBy(1_000)
        val live = r.interpreter()
        live.start("live")
        advanceTimeBy(8_000) // three sentences spoken back to back
        live.abort()
        assertEquals(phrases.map { "SPK" to dictionary.getValue(it) }, r.spoken)
        val tasks = r.c.tasksCompletedBy().mapKeys { r.c.nameOf(it.key) }
        assertTrue(tasks.keys.containsAll(listOf("MIC", "EAR", "TR", "SPK")), "every phone contributed: $tasks")
        assertTrue("SPK2" !in tasks, "speech is pinned to SPK")
        // Overlap: sentence 2 had finished recording before sentence 1 finished being spoken.
        val listened2 = r.progress.first { it.first == 1 && it.second == 0 }.third
        val spoken1 = r.progress.first { it.first == 0 && it.second == 3 }.third
        assertTrue(listened2 < spoken1 + 2_000, "listening runs alongside translating/speaking")
        val first = r.progress.first { it.first == 0 && it.second == 3 }.third - r.progress.first { it.first == 0 && it.second == 0 }.third
        println("BENCH spike=mesh env=fake metric=interpreter_after_speech_ms value=$first stages=4")
    }

    @Test
    fun everyStageCanBePinned_soEachRunsOnItsOwnPhoneEvenWhenOnePhoneCouldDoItAll() = runTest {
        // Four identical all-rounder phones: unpinned, the scheduler would happily put the middle stages anywhere.
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 10))
        val c = Coordinator(net.node("C"), backgroundScope, secret, MeshConfig(), clock, "fake")
        val allRounder: Map<String, TaskExecutor> = mapOf(
            Interpreter.LISTEN to Interpreter.listenExecutor({ delay(1_000); phrases[0].encodeToByteArray() }, clock),
            Interpreter.stt("hi") to Interpreter.sttExecutor({ pcm, _ -> delay(400); pcm.decodeToString() }, clock),
            Interpreter.translate("hi", "en") to Interpreter.translateExecutor({ t, _, _ -> delay(200); dictionary.getValue(t) }, clock),
            Interpreter.speak("en") to Interpreter.speakExecutor({ _, _ -> delay(500) }, clock),
        )
        for (name in listOf("P1", "P2", "P3", "P4")) {
            Worker(net.node(name), backgroundScope, secret, { caps(allRounder.keys.toList()) }, allRounder, clock = clock).start()
        }
        c.start()
        advanceTimeBy(1_000)
        val ranOn = mutableMapOf<Int, MutableSet<String>>()
        val live = LiveInterpreter(c, Direction.HI_EN, micPhone = "P1", speakerPhone = "P4", sttPhone = "P2", translatePhone = "P3") { _, stage, _, phone ->
            ranOn.getOrPut(stage) { mutableSetOf() } += phone
        }
        live.start("spread")
        advanceTimeBy(6_000)
        live.abort()
        assertEquals(mapOf(0 to setOf("P1"), 1 to setOf("P2"), 2 to setOf("P3"), 3 to setOf("P4")), ranOn.toMap())
    }

    @Test
    fun silenceIsNotSpokenAndCausesNoErrors() = runTest {
        val r = rig(script = emptyList())
        advanceTimeBy(1_000)
        val live = r.interpreter()
        live.start("live")
        advanceTimeBy(5_000)
        live.abort()
        assertTrue(r.spoken.isEmpty())
        assertTrue(r.progress.any { it.second == 3 }, "silent sentences still flow through (and are skipped)")
    }

    @Test
    fun speakerPhoneDies_speechMovesToAnotherSpeaker_andTheInterpreterCarriesOn() = runTest {
        val r = rig()
        advanceTimeBy(1_000)
        val live = r.interpreter()
        live.start("live")
        advanceTimeBy(3_400) // the first sentence has just been spoken on SPK
        r.net.kill(NodeId("SPK"))
        advanceTimeBy(14_000)
        live.abort()
        assertEquals(phrases.map { dictionary.getValue(it) }, r.spoken.map { it.second })
        assertEquals("SPK", r.spoken.first().first)
        assertTrue(r.spoken.drop(1).all { it.first == "SPK2" }, "later sentences spoken on SPK2: ${r.spoken}")
        assertTrue(r.c.events.any { it is CoordinatorEvent.PinFallback && it.pinTo == "SPK" })
    }
}
