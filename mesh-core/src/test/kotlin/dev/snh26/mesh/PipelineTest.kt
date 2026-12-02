package dev.snh26.mesh

import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Feature #1: pipeline jobs. Items flow through stages that need DIFFERENT abilities; stages run on the phones that
 * have them, overlap across phones, can be pinned to one phone, and keep going when a phone dies. Virtual time, env=fake.
 */
class PipelineTest {
    private val secret = MeshSecret("482913")

    // Three toy abilities. Each transforms text so the final output proves every stage ran, in order.
    private val A = "test.upper"
    private val B = "test.reverse"
    private val C = "test.exclaim"

    /** Counts what each phone executed, per kind. */
    private class Counter {
        val byKind = mutableMapOf<String, Int>()
        fun add(kind: String) { byKind[kind] = (byKind[kind] ?: 0) + 1 }
    }

    private fun executor(kind: String, costMs: Long, counter: Counter) = TaskExecutor { input ->
        delay(costMs)
        counter.add(kind)
        val s = input.decodeToString()
        when (kind) {
            A -> s.uppercase()
            B -> s.reversed()
            else -> "$s!"
        }.encodeToByteArray()
    }

    private fun expected(s: String) = s.uppercase().reversed() + "!"

    private fun caps(kinds: List<String>) =
        Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "fake", kinds = kinds)

    private class Mesh(val net: FakeNetwork, val c: Coordinator, val counters: Map<String, Counter>, val stageDone: List<StageDone>)

    /** [phones]: name -> (kinds it can run, ms per task). The coordinator only coordinates. */
    private fun TestScope.mesh(phones: Map<String, Pair<List<String>, Long>>, config: MeshConfig = MeshConfig()): Mesh {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 30, latencyJitterMs = 10))
        val done = mutableListOf<StageDone>()
        val c = Coordinator(net.node("C"), backgroundScope, secret, config, clock, "fake", onTaskDone = { done += it })
        val counters = phones.mapValues { Counter() }
        phones.forEach { (name, spec) ->
            val (kinds, cost) = spec
            Worker(net.node(name), backgroundScope, secret, { caps(kinds) },
                kinds.associateWith { executor(it, cost, counters.getValue(name)) }, config, clock = clock).start()
        }
        c.start()
        return Mesh(net, c, counters, done)
    }

    private val words = listOf("mesh", "phones", "offline", "hindi", "english", "relief")
    private fun inputs() = words.map { it.encodeToByteArray() }

    @Test
    fun eachStageRunsOnlyOnPhonesWithThatAbility_andOutputsAreCorrect() = runTest {
        val m = mesh(mapOf(
            "W1" to (listOf(A) to 100L),
            "W2" to (listOf(B) to 100L),
            "W3" to (listOf(C) to 100L),
        ))
        advanceTimeBy(1_000)
        val out = m.c.runPipeline("p", listOf(Stage(A), Stage(B), Stage(C)), inputs())
        assertEquals(words.map(::expected), out.map { it.decodeToString() })
        assertEquals(mapOf(A to words.size), m.counters.getValue("W1").byKind)
        assertEquals(mapOf(B to words.size), m.counters.getValue("W2").byKind)
        assertEquals(mapOf(C to words.size), m.counters.getValue("W3").byKind)
        // Every stage of every item is reported (drives the live task chart), and only the last one is final.
        assertEquals(words.size * 3, m.stageDone.size)
        assertEquals(words.size, m.stageDone.count { it.isFinal })
    }

    @Test
    fun stagesOverlapAcrossPhones_muchFasterThanOnePhoneDoingEverything() = runTest {
        val cost = 300L
        val m = mesh(mapOf(
            "W1" to (listOf(A) to cost),
            "W2" to (listOf(B) to cost),
            "W3" to (listOf(C) to cost),
        ))
        advanceTimeBy(1_000)
        val t0 = currentTime
        m.c.runPipeline("p", listOf(Stage(A), Stage(B), Stage(C)), inputs())
        val pipelined = currentTime - t0
        val onePhone = words.size * 3 * cost // one phone with all three abilities, no network
        println("BENCH spike=mesh env=fake metric=pipeline_ms value=$pipelined items=${words.size} stages=3 one_phone_ms=$onePhone")
        // Ideal pipeline: (items + stages - 1) × cost = 2400 ms vs 5400 ms; allow for network latency.
        assertTrue(pipelined < onePhone * 0.6, "pipelined=$pipelined onePhone=$onePhone")
        // Proof of overlap: some stage-B work finished before the last stage-A work did.
        val lastA = m.stageDone.filter { it.kind == A }.maxOf { it.at }
        val firstB = m.stageDone.filter { it.kind == B }.minOf { it.at }
        assertTrue(firstB < lastA, "stages should overlap")
    }

    @Test
    fun pinnedStageRunsOnlyOnThePinnedPhone() = runTest {
        val m = mesh(mapOf(
            "W1" to (listOf(A, B) to 100L),
            "W2" to (listOf(A, B) to 100L),
            "W3" to (listOf(A, B) to 100L),
        ))
        advanceTimeBy(1_000)
        val out = m.c.runPipeline("p", listOf(Stage(A, pinTo = "W2"), Stage(B)), inputs())
        assertEquals(words.map { it.uppercase().reversed() }, out.map { it.decodeToString() })
        assertEquals(words.size, m.counters.getValue("W2").byKind[A])
        assertEquals(null, m.counters.getValue("W1").byKind[A])
        assertEquals(null, m.counters.getValue("W3").byKind[A])
    }

    @Test
    fun pinnedPhoneDies_stageFallsBackToAnotherPhone_andThePipelineCompletes() = runTest {
        val m = mesh(mapOf(
            "W1" to (listOf(A, B) to 300L),
            "W2" to (listOf(A, B) to 300L),
        ), MeshConfig(speculation = false))
        advanceTimeBy(1_000)
        val run = async { m.c.runPipeline("p", listOf(Stage(A, pinTo = "W2"), Stage(B)), inputs()) }
        advanceTimeBy(700)
        m.net.kill(NodeId("W2")) // the phone the stage was pinned to goes into airplane mode
        val out = run.await()
        assertEquals(words.map { it.uppercase().reversed() }, out.map { it.decodeToString() })
        assertTrue(m.c.events.any { it is CoordinatorEvent.PinFallback && it.pinTo == "W2" })
        assertTrue((m.counters.getValue("W1").byKind[A] ?: 0) > 0, "W1 took over the pinned stage")
    }

    @Test
    fun streamAcceptsItemsOverTime_andReportsEachItemAsItFinishes() = runTest {
        val m = mesh(mapOf("W1" to (listOf(A) to 100L), "W2" to (listOf(B) to 100L)))
        advanceTimeBy(1_000)
        val finished = mutableListOf<Pair<Int, String>>()
        val stream = m.c.openPipeline("live", listOf(Stage(A), Stage(B))) { item, out -> finished += item to out.decodeToString() }
        val producer = backgroundScope.launch {
            for (w in words.take(3)) {
                stream.push(w.encodeToByteArray())
                delay(1_000) // like sentences spoken one after another
            }
        }
        advanceTimeBy(800) // item 0 is done (~300 ms); item 1 isn't even pushed until 1 s
        assertEquals(listOf(0 to "HSEM"), finished, "the first item is reported long before the stream closes")
        producer.join()
        stream.close()
        assertEquals(listOf(0 to "HSEM", 1 to "SENOHP", 2 to "ENILFFO"), finished)
    }

    @Test
    fun sideEffectStageNeverGetsABackupCopy() = runTest {
        // A slow phone holds the stage while a fast idle phone could copy it: fine for normal stages, but a stage that
        // records or plays audio must run exactly once per item.
        val m = mesh(mapOf("SLOW" to (listOf(A) to 2_000L), "FAST" to (listOf(A) to 100L)))
        advanceTimeBy(1_000)
        m.c.runPipeline("p", listOf(Stage(A, pinTo = "SLOW", idempotent = false)), inputs().take(2))
        assertTrue(m.c.events.none { it is CoordinatorEvent.TaskSpeculated })
        assertEquals(2, m.counters.getValue("SLOW").byKind[A])
        assertEquals(null, m.counters.getValue("FAST").byKind[A])
    }

    @Test
    fun phoneKilledMidPipeline_itsItemsMigrate_andResultsAreStillCorrect() = runTest {
        val m = mesh(mapOf(
            "W1" to (listOf(A, B) to 400L),
            "W2" to (listOf(A, B) to 400L),
            "W3" to (listOf(A, B) to 400L),
        ))
        advanceTimeBy(1_000)
        val run = async { m.c.runPipeline("p", listOf(Stage(A), Stage(B)), inputs()) }
        advanceTimeBy(600)
        m.net.kill(NodeId("W3"))
        assertContentEquals(words.map { it.uppercase().reversed() }, run.await().map { it.decodeToString() })
    }

    @Test
    fun plainJobsAreOneStagePipelines_taskIdsUnchanged() = runTest {
        val m = mesh(mapOf("W1" to (listOf(A) to 100L), "W2" to (listOf(A) to 100L)))
        advanceTimeBy(1_000)
        val out = m.c.run(dev.snh26.mesh.job.MeshJob("j", A, inputs()))
        assertEquals(words.map { it.uppercase() }, out.map { it.decodeToString() })
        assertEquals(words.indices.toSet(), m.stageDone.map { it.item }.toSet())
        assertTrue(m.stageDone.all { it.stage == 0 && it.isFinal })
    }
}
