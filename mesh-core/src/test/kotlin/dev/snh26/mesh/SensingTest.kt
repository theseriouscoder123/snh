package dev.snh26.mesh

import dev.snh26.mesh.job.Sensing
import dev.snh26.mesh.job.Sensing.CaptureInfo
import dev.snh26.mesh.job.Sensing.SenseReading
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Feature #6 on the JVM: survey jobs (every phone answers for itself), synced capture timing, snapshot summary. env=fake. */
class SensingTest {
    private val secret = MeshSecret("482913")

    private fun caps(kinds: Collection<String>) =
        Capabilities(8, 4096, hasCamera = true, hasMic = true, batteryPct = 80, charging = false, netType = "fake", kinds = kinds.toList())

    private fun TestScope.mesh(phones: Map<String, Map<String, TaskExecutor>>): Pair<FakeNetwork, Coordinator> {
        val clock = { testScheduler.currentTime }
        val net = FakeNetwork(backgroundScope, clock, FakeNetwork.Config(latencyMeanMs = 40, latencyJitterMs = 5))
        val c = Coordinator(net.node("C"), backgroundScope, secret, MeshConfig(), clock, "fake")
        phones.forEach { (name, ex) -> Worker(net.node(name), backgroundScope, secret, { caps(ex.keys) }, ex, clock = clock).start() }
        c.start()
        return net to c
    }

    /** A "sensor" that reports which phone it is on (as its battery level) after [ms]. */
    private fun sensor(battery: Int, ms: Long = 500) = mapOf<String, TaskExecutor>(
        Sensing.SENSE to Sensing.senseExecutor({ delay(ms); SenseReading(batteryPct = battery) }, { 0L }),
    )

    @Test
    fun surveyAsksEveryCapablePhoneOnce_andEachAnswersForItself() = runTest {
        val (_, c) = mesh(mapOf("A" to sensor(11), "B" to sensor(22, ms = 3_000), "C2" to sensor(33), "NOSENSE" to emptyMap()))
        advanceTimeBy(1_000)
        val res = async { c.survey("snap", Sensing.SENSE) { Sensing.encodeSense(Sensing.SenseRequest()) } }
        advanceTimeBy(5_000)
        val readings = res.await().mapValues { (_, b) -> Sensing.decodeReading(b!!).batteryPct }
        // B is slow, but nobody else answers for it (no backup copy): its own reading arrives.
        assertEquals(mapOf("A" to 11, "B" to 22, "C2" to 33), readings)
        assertTrue(c.events.none { it is CoordinatorEvent.TaskSpeculated })
    }

    @Test
    fun aPhoneThatLeavesIsReportedMissing_notAnsweredByAnotherPhone() = runTest {
        val (net, c) = mesh(mapOf("A" to sensor(11), "B" to sensor(22, ms = 4_000)))
        advanceTimeBy(1_000)
        val res = async { c.survey("snap", Sensing.SENSE) { Sensing.encodeSense(Sensing.SenseRequest()) } }
        advanceTimeBy(1_000)
        net.kill(NodeId("B"))
        advanceTimeBy(15_000) // B is declared dead
        val out = res.await()
        assertEquals(11, Sensing.decodeReading(out.getValue("A")!!).batteryPct)
        assertNull(out.getValue("B"), "B's reading is missing, not faked by A")
        assertEquals(listOf("No answer from: B"), Sensing.summary(out.mapValues { it.value?.let(Sensing::decodeReading) }).takeLast(1))
    }

    @Test
    fun syncedCapture_offsetsEachPhoneByHalfItsRoundTrip_soPhotosLineUp() = runTest {
        val takenAt = mutableMapOf<String, Long>()
        val clock = { testScheduler.currentTime }
        fun camera(name: String) = mapOf<String, TaskExecutor>(
            Sensing.CAMERA to Sensing.cameraExecutor { req ->
                delay(req.delayMs)
                takenAt[name] = clock()
                CaptureInfo(width = 1, height = 1) to byteArrayOf(1)
            },
        )
        val (net, c) = mesh(mapOf("NEAR" to camera("NEAR"), "MID" to camera("MID"), "FAR" to camera("FAR")))
        net.setExtraLatency(NodeId("MID"), 150)
        net.setExtraLatency(NodeId("FAR"), 300)
        advanceTimeBy(2_000)

        suspend fun capture(delays: Map<String, Long>): Long {
            takenAt.clear()
            val r = async { c.survey("cap-${clock()}", Sensing.CAMERA) { Sensing.encodeCapture(Sensing.CaptureRequest(delays.getValue(it))) } }
            advanceTimeBy(3_000)
            r.await()
            return takenAt.values.max() - takenAt.values.min()
        }

        val naive = capture(mapOf("NEAR" to 1_000L, "MID" to 1_000L, "FAR" to 1_000L))
        val rtts = mutableMapOf<String, Long?>()
        for (p in listOf("NEAR", "MID", "FAR")) {
            val r = async { (1..3).mapNotNull { c.ping(NodeId(p)) }.minOrNull() }
            advanceTimeBy(3_000)
            rtts[p] = r.await()
        }
        val synced = capture(Sensing.syncDelays(rtts, leadMs = 1_000))
        println("BENCH spike=mesh env=fake metric=sync_capture_spread_ms value=$synced naive_ms=$naive phones=3")
        assertTrue(naive >= 250, "without offsets the far phone shoots ~300 ms late: $naive")
        assertTrue(synced <= 30, "with offsets the photos line up: $synced ms")
    }

    @Test
    fun syncDelaysNeverGoNegative_andUnknownRoundTripMeansNoOffset() {
        assertEquals(mapOf("A" to 950L, "B" to 0L, "C" to 1_000L), Sensing.syncDelays(mapOf("A" to 100L, "B" to 5_000L, "C" to null), 1_000))
    }

    @Test
    fun photoFrameRoundTrips() {
        val jpeg = ByteArray(5_000) { it.toByte() }
        val (info, back) = Sensing.decodePhoto(Sensing.encodePhoto(CaptureInfo(640, 480, openMs = 700, lateMs = 12), jpeg))
        assertEquals(CaptureInfo(640, 480, openMs = 700, lateMs = 12), info)
        assertContentEquals(jpeg, back)
    }

    @Test
    fun summaryPointsOutTheInterestingPhones() {
        val s = Sensing.summary(mapOf(
            "A31" to SenseReading(noiseDbfs = -31.2, lux = 220.0, motion = 0.01, batteryPct = 64, charging = false),
            "M04" to SenseReading(noiseDbfs = -58.0, lux = 3.4, motion = 0.40, batteryPct = 12, charging = false),
            "Pixel" to SenseReading(noiseDbfs = -45.0, lux = null, motion = 0.02, batteryPct = 9, charging = true),
        ))
        assertEquals(listOf(
            "Loudest: A31 (-31 dBFS), quietest: M04 (-58 dBFS)",
            "Darkest: M04 (3 lux), brightest: A31 (220 lux)",
            "Moving: M04",
            "Low battery: M04 (12%)", // the Pixel is lower but charging
        ), s)
    }

    @Test
    fun summarySaysWhenEveryPhoneReadsTheSame() {
        val same = SenseReading(noiseDbfs = -77.2, lux = 0.0, motion = 0.0)
        assertEquals(
            listOf("Noise: the same everywhere (-77 dBFS)", "Light: the same everywhere (0 lux)", "No phone is moving"),
            Sensing.summary(mapOf("A" to same, "B" to same.copy(noiseDbfs = -76.9))),
        )
    }
}
