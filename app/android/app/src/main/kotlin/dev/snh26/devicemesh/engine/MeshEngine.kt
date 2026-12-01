package dev.snh26.devicemesh.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dev.snh26.mesh.Coordinator
import dev.snh26.mesh.LocalCompute
import dev.snh26.mesh.MeshConfig
import dev.snh26.mesh.NodeStatus
import dev.snh26.mesh.Worker
import dev.snh26.mesh.job.HashTileExecutor
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.FrameCodec
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

enum class Role { COORDINATOR, WORKER }

/**
 * Process-wide mesh session: owns the Nearby transport and the mesh-core Coordinator or Worker.
 * Flutter drives it through MainActivity's platform channels; MeshService keeps the process alive.
 *
 * Threading: all mesh state is touched only on [meshDispatcher] (one thread), as mesh-core requires.
 * CPU-heavy tile work hops to Dispatchers.Default so heartbeats keep flowing.
 */
object MeshEngine {
    private val meshDispatcher = Dispatchers.Default.limitedParallelism(1)
    // A failing Nearby call (e.g. a missing permission) must show up in the log, not kill the app.
    private val crashGuard = CoroutineExceptionHandler { _, e -> log("MESH error ${e.javaClass.simpleName}: ${e.message}") }
    private val scope = CoroutineScope(SupervisorJob() + meshDispatcher + crashGuard)

    private lateinit var app: Context
    private var transport: NearbyTransport? = null
    private var coordinator: Coordinator? = null
    private var worker: Worker? = null
    private var role: Role? = null
    private var deviceName = ""
    private var rounds = 0
    @Volatile private var busy: String? = null
    private val logLines = ArrayDeque<String>()

    fun init(ctx: Context) {
        app = ctx.applicationContext
    }

    private fun clock() = SystemClock.elapsedRealtime()

    /** Every line goes to logcat (BENCH lines under tag BENCH, picked up by tools/collect_logs.ps1) and the UI. */
    fun log(line: String) {
        Log.i(if (line.startsWith("BENCH")) "BENCH" else "MESH", line)
        synchronized(logLines) {
            logLines.addLast(line)
            while (logLines.size > 60) logLines.removeFirst()
        }
    }

    private fun bench(metric: String, value: Long, extra: String = "") =
        log("BENCH spike=mesh env=real dev=$deviceName metric=$metric value=$value $extra".trim())

    private fun capabilities(): Capabilities {
        val bm = app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val mem = ActivityManager.MemoryInfo().also {
            (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
        }
        return Capabilities(
            cpuCores = Runtime.getRuntime().availableProcessors(),
            ramMb = mem.totalMem / (1024 * 1024),
            hasCamera = app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY),
            hasMic = app.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
            batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = bm.isCharging,
            netType = "nearby",
        )
    }

    private fun executor(rounds: Int): TaskExecutor {
        val inner = HashTileExecutor(rounds)
        return TaskExecutor { input -> withContext(Dispatchers.Default) { inner.execute(input) } }
    }

    fun start(role: Role, name: String, pairingCode: String, rounds: Int) {
        if (this.role != null) return
        this.role = role
        deviceName = name
        this.rounds = rounds
        val t = NearbyTransport(app, name, ::log)
        val codec = FrameCodec(FrameCodec.keyFromPairingCode(pairingCode))
        transport = t
        ContextCompat.startForegroundService(app, Intent(app, MeshService::class.java))
        log("SETUP role=$role name=$name rounds=$rounds")
        scope.launch {
            when (role) {
                // The coordinator phone computes too (Phase 1): it's often the fastest phone in the room.
                Role.COORDINATOR -> coordinator = Coordinator(
                    t, scope, codec, MeshConfig(), ::clock, "real", ::log,
                    local = LocalCompute(capabilities(), executor(rounds)), localName = name,
                ).also { it.start() }
                Role.WORKER -> worker = Worker(t, scope, codec, ::capabilities, executor(rounds), MeshConfig(), ::log).also { it.start() }
            }
        }
    }

    fun stop() {
        scope.coroutineContext.cancelChildren() // ends heartbeats, event collection and any running action
        transport?.stop()
        transport = null
        coordinator = null
        worker = null
        role = null
        busy = null
        app.stopService(Intent(app, MeshService::class.java))
        log("MESH stopped")
    }

    private fun action(label: String, block: suspend Coordinator.() -> Unit) {
        val c = coordinator ?: return
        if (busy != null) return
        busy = label
        scope.launch {
            try {
                c.block()
            } finally {
                busy = null
            }
        }
    }

    private fun Coordinator.aliveIds() = snapshot().filter { it.status == NodeStatus.ALIVE }.map { it.id }

    /** 100 small ping-pongs per worker. Summarise p50/p95 with tools/bench_summary.py. */
    fun rttTest() = action("RTT x100") {
        for (id in aliveIds()) {
            var lost = 0
            repeat(100) {
                val rtt = ping(id)
                if (rtt == null) lost++ else bench("rtt_ms", rtt, "peer=${nameOf(id)}")
            }
            bench("rtt_lost", lost.toLong(), "peer=${nameOf(id)} of=100")
        }
    }

    /** Effective throughput = payload / round trip (includes latency, so it slightly underestimates). */
    fun throughputTest() = action("Throughput") {
        for (id in aliveIds()) {
            for ((size, runs) in listOf(100 * 1024 to 10, 1024 * 1024 to 5)) {
                repeat(runs) {
                    val rtt = ping(id, payloadBytes = size, timeoutMs = 30_000)
                    if (rtt == null) bench("throughput_timeout", 1, "peer=${nameOf(id)} bytes=$size")
                    else bench("throughput_kBps", size.toLong() * 1000 / 1024 / rtt.coerceAtLeast(1), "peer=${nameOf(id)} bytes=$size rtt_ms=$rtt")
                }
            }
        }
    }

    /** One ping per worker per second for [minutes]; counts losses. */
    fun soakTest(minutes: Int) = action("Soak ${minutes}m") {
        val end = clock() + minutes * 60_000L
        val sent = mutableMapOf<String, Int>()
        val lost = mutableMapOf<String, Int>()
        log("MESH soak_start minutes=$minutes workers=${aliveIds().size}")
        while (clock() < end) {
            for (w in snapshot()) {
                sent[w.name] = (sent[w.name] ?: 0) + 1
                if (w.status != NodeStatus.ALIVE || ping(w.id, timeoutMs = 3_000) == null) lost[w.name] = (lost[w.name] ?: 0) + 1
            }
            delay(1_000)
        }
        for ((n, s) in sent) bench("soak_lost", (lost[n] ?: 0).toLong(), "peer=$n sent=$s minutes=$minutes")
        log("MESH soak_done")
    }

    fun meshJob() = action("Tile job (mesh)") {
        val job = TileJob("job-${clock()}", Random(1).nextBytes(TILES * 64 * 1024), TILES)
        val t0 = clock()
        val result = runJob(job)
        bench("mesh_job_ms", clock() - t0, "tiles=$TILES rounds=$rounds workers=${aliveIds().size} result=${result.take(12)}")
    }

    /** Baseline: the same job on this phone alone, no network. */
    fun localJob() {
        if (busy != null || role == null) return
        busy = "Tile job (local)"
        scope.launch {
            try {
                val job = TileJob("local", Random(1).nextBytes(TILES * 64 * 1024), TILES)
                val t0 = clock()
                val result = job.runLocally(executor(rounds))
                bench("local_job_ms", clock() - t0, "tiles=$TILES rounds=$rounds result=${result.take(12)}")
            } finally {
                busy = null
            }
        }
    }

    /** UI state as JSON (org.json keeps the platform channel simple: Dart just jsonDecodes a string). */
    suspend fun snapshot(): String = withContext(meshDispatcher) {
        val workers = JSONArray()
        coordinator?.snapshot()?.forEach { w ->
            workers.put(
                JSONObject()
                    .put("id", w.id.v).put("name", w.name).put("status", w.status.name)
                    .put("inFlight", w.inFlight).put("completed", w.completed)
                    .put("cores", w.caps.cpuCores).put("battery", w.caps.batteryPct).put("charging", w.caps.charging)
                    .put("isLocal", w.isLocal).put("avgTaskMs", w.avgTaskMs ?: JSONObject.NULL)
            )
        }
        val log = synchronized(logLines) { JSONArray(logLines.toList()) }
        JSONObject()
            .put("role", role?.name ?: JSONObject.NULL)
            .put("name", deviceName)
            .put("busy", busy ?: JSONObject.NULL)
            .put("connected", worker?.connectedTo != null)
            .put("tasksExecuted", worker?.tasksExecuted ?: 0)
            .put("workers", workers)
            .put("log", log)
            .toString()
    }

    const val TILES = 24
}
