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
import dev.snh26.mesh.job.FractalTile
import dev.snh26.mesh.job.Gateway
import dev.snh26.mesh.job.GatewayRequest
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.MeshJob
import dev.snh26.mesh.job.PhotoAnalysis
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.NodeId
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
    /** Shown on the coordinator's screen so people can type it on their phones. Never logged. */
    private var pairingCode = ""
    private var requireApproval = false
    private var rounds = 0
    private var executors: Executors? = null

    /** Per-job events for Flutter (start / task / done / error). Set by MainActivity; called on the main thread. */
    @Volatile var jobSink: ((Map<String, Any?>) -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var fractalTiles: List<FractalTile> = emptyList()
    private var currentKind: String? = null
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
            kinds = executors?.kinds() ?: listOf(TaskKinds.HASH),
        )
    }


    fun start(role: Role, name: String, pairingCode: String, rounds: Int, requireApproval: Boolean) {
        if (this.role != null) return
        this.role = role
        deviceName = name
        this.rounds = rounds
        this.pairingCode = pairingCode
        this.requireApproval = requireApproval
        val t = NearbyTransport(app, name, ::log)
        val secret = MeshSecret(pairingCode)
        val config = MeshConfig(requireApproval = requireApproval)
        transport = t
        val ex = Executors(app, rounds)
        executors = ex
        ContextCompat.startForegroundService(app, Intent(app, MeshService::class.java))
        log("SETUP role=$role name=$name rounds=$rounds approval=$requireApproval")
        scope.launch {
            when (role) {
                // The coordinator phone computes too (Phase 1): it's often the fastest phone in the room.
                Role.COORDINATOR -> coordinator = Coordinator(
                    t, scope, secret, config, ::clock, "real", ::log,
                    local = LocalCompute(::capabilities, ex.byKind), localName = name,
                    onTaskDone = ::onTaskDone,
                ).also { it.start() }
                Role.WORKER -> worker = Worker(t, scope, secret, ::capabilities, ex.byKind, config, ::log).also { it.start() }
            }
        }
    }

    fun stop() {
        scope.coroutineContext.cancelChildren() // ends heartbeats, event collection and any running action
        transport?.stop()
        transport = null
        coordinator = null
        worker = null
        executors = null
        role = null
        busy = null
        app.stopService(Intent(app, MeshService::class.java))
        log("MESH stopped")
    }

    /** The coordinator's user approved / declined a phone that asked to join (see MeshConfig.requireApproval). */
    fun approve(id: String) = scope.launch { coordinator?.approve(NodeId(id)) }
    fun deny(id: String) = scope.launch { coordinator?.deny(NodeId(id)) }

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
                val result = job.runLocally(executors!!.byKind.getValue(TaskKinds.HASH))
                bench("local_job_ms", clock() - t0, "tiles=$TILES rounds=$rounds result=${result.take(12)}")
            } finally {
                busy = null
            }
        }
    }

    // ---------------- Use cases ----------------

    private fun emit(event: Map<String, Any?>) {
        val sink = jobSink ?: return
        main.post { sink(event) }
    }

    /** Runs [job] across the mesh with start/done/error events; [onDone] turns raw results into a summary. */
    private fun runUseCase(label: String, job: MeshJob, meta: Map<String, Any?>, onDone: (List<ByteArray>, Long) -> Unit) =
        action(label) {
            currentKind = job.kind
            emit(mapOf("type" to "start", "jobId" to job.id, "kind" to job.kind, "total" to job.inputs.size) + meta)
            val t0 = clock()
            try {
                val results = run(job)
                val ms = clock() - t0
                bench("${job.kind}_job_ms", ms, "tasks=${job.inputs.size} phones=${aliveIds().size}")
                onDone(results, ms)
                emit(mapOf("type" to "done", "jobId" to job.id, "kind" to job.kind, "ms" to ms,
                    "byPhone" to tasksCompletedBy().mapKeys { nameOf(it.key) }))
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "jobId" to job.id, "message" to (e.message ?: e.javaClass.simpleName)))
                throw e
            }
        }

    /** Use case A. */
    fun fractalJob(width: Int, height: Int, tilesX: Int, tilesY: Int, maxIter: Int) {
        val tiles = Mandelbrot.tiles(width, height, tilesX, tilesY, maxIter = maxIter)
        fractalTiles = tiles
        runUseCase("Fractal", Mandelbrot.job("fractal-${clock()}", tiles),
            mapOf("width" to width, "height" to height)) { _, _ -> }
    }

    /** Use case B. Each request map: {"type":"weather","latitude":..,"longitude":..,"place":..} or {"type":"internet_check"}. */
    fun gatewayJob(requests: List<Map<String, Any?>>) {
        val parsed = requests.map { r ->
            when (r["type"]) {
                "weather" -> GatewayRequest.Weather((r["latitude"] as Number).toDouble(), (r["longitude"] as Number).toDouble(), r["place"] as String)
                else -> GatewayRequest.InternetCheck
            }
        }
        runUseCase("Internet gateway", Gateway.job("gateway-${clock()}", parsed), emptyMap()) { _, _ -> }
    }

    /** Use case E: photos picked/taken in Flutter are passed as file paths; downscaled here before going on the radio. */
    fun photoJob(paths: List<String>) {
        if (busy != null || coordinator == null) return
        scope.launch {
            val jpegs = try {
                withContext(Dispatchers.IO) { paths.map { Executors.prepareJpeg(it) } }
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "jobId" to "photos", "message" to (e.message ?: "cannot read photo")))
                return@launch
            }
            bench("photo_upload_kb", jpegs.sumOf { it.size }.toLong() / 1024, "photos=${jpegs.size}")
            runUseCase("Photo analysis", PhotoAnalysis.job("photos-${clock()}", jpegs), emptyMap()) { _, _ -> }
        }
    }

    /** Coordinator callback (mesh thread) for each finished task: decode by kind and stream it to Flutter. */
    private fun onTaskDone(jobId: String, taskId: Int, phone: String, result: ByteArray) {
        val base = mapOf("type" to "task", "jobId" to jobId, "taskId" to taskId, "phone" to phone)
        val extra: Map<String, Any?> = when (currentKind) {
            TaskKinds.MANDELBROT -> fractalTiles.getOrNull(taskId)?.let { t ->
                mapOf("x" to t.x, "y" to t.y, "w" to t.w, "h" to t.h, "pixels" to result)
            } ?: emptyMap()
            TaskKinds.FETCH, TaskKinds.LABEL -> mapOf("result" to result.decodeToString())
            else -> emptyMap()
        }
        emit(base + extra)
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
                    .put("kinds", JSONArray(w.caps.kinds))
            )
        }
        val pending = JSONArray()
        coordinator?.pendingJoins()?.forEach { p ->
            pending.put(JSONObject().put("id", p.id.v).put("name", p.name).put("verifyCode", p.verifyCode).put("cores", p.caps.cpuCores))
        }
        val held = worker?.heldData()
        val log = synchronized(logLines) { JSONArray(logLines.toList()) }
        JSONObject()
            .put("role", role?.name ?: JSONObject.NULL)
            .put("name", deviceName)
            .put("busy", busy ?: JSONObject.NULL)
            .put("connected", worker?.connectedTo != null)
            .put("tasksExecuted", worker?.tasksExecuted ?: 0)
            .put("workers", workers)
            .put("pendingJoins", pending)
            .put("pairingCode", if (role == Role.COORDINATOR) pairingCode else JSONObject.NULL)
            .put("requireApproval", requireApproval)
            .put("workerState", worker?.state?.name ?: JSONObject.NULL)
            .put("verifyCode", worker?.verifyCode ?: JSONObject.NULL)
            .put("lastError", worker?.lastError ?: JSONObject.NULL)
            .put("heldResults", held?.cachedResults ?: 0)
            .put("heldBytes", held?.cachedBytes ?: 0)
            .put("runningTasks", held?.running ?: 0)
            .put("log", log)
            .toString()
    }

    const val TILES = 24
}
