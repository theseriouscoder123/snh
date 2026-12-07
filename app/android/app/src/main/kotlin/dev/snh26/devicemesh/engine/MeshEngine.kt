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
import dev.snh26.mesh.CoordinatorEvent
import dev.snh26.mesh.StageDone
import dev.snh26.mesh.MeshConfig
import dev.snh26.mesh.NodeStatus
import dev.snh26.mesh.MeshNode
import dev.snh26.mesh.Why
import dev.snh26.mesh.ActivityLog
import dev.snh26.mesh.TrustPolicy
import dev.snh26.mesh.dutyCycled
import dev.snh26.mesh.Worker
import dev.snh26.mesh.LiveInterpreter
import dev.snh26.mesh.job.Interpreter
import dev.snh26.mesh.job.Sensing
import dev.snh26.mesh.job.Stage
import dev.snh26.mesh.job.FractalTile
import dev.snh26.mesh.job.DocScan
import dev.snh26.mesh.job.Ocr
import dev.snh26.mesh.hop.HopHeader
import dev.snh26.mesh.hop.HopKinds
import dev.snh26.mesh.job.Gateway
import dev.snh26.mesh.job.GatewayRequest
import dev.snh26.mesh.job.Mandelbrot
import dev.snh26.mesh.job.MeshJob
import dev.snh26.mesh.job.PhotoAnalysis
import dev.snh26.mesh.job.Triage
import dev.snh26.mesh.job.SlowedExecutor
import dev.snh26.mesh.job.TaskExecutor
import dev.snh26.mesh.job.TaskKinds
import dev.snh26.mesh.job.TileJob
import dev.snh26.mesh.plugin.PluginPackage
import dev.snh26.mesh.plugin.PluginShelf
import dev.snh26.mesh.protocol.Capabilities
import dev.snh26.mesh.protocol.RelayBoard
import dev.snh26.mesh.relay.Relay
import dev.snh26.mesh.job.PhotoShrink
import dev.snh26.mesh.job.Transcribe
import dev.snh26.mesh.job.VideoShrink
import dev.snh26.mesh.relay.RelayMessage
import dev.snh26.mesh.security.MeshSecret
import dev.snh26.mesh.transport.FakeNetwork
import dev.snh26.mesh.transport.NodeId
import dev.snh26.mesh.transport.Transport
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
    /** Simulator mode only: the in-process network the simulated phones live on. */
    private var simNet: FakeNetwork? = null
    private var simWorkers: List<MeshNode> = emptyList()
    /** Why the last session ended, when the user didn't end it here ("closed": the coordinator closed the mesh). */
    private var endedReason: String? = null
    /** "real" on a phone, "emulator" on an emulator, "sim" in simulator mode. Every BENCH line carries it. */
    private var env = "real"
    /** Nearby connection type for this session (A/B test, see NearbyTransport). On every BENCH line. */
    private var radio = "balanced"
    private var sessionStart = 0L
    private val timeline = ArrayDeque<JSONObject>()
    private var eventsSeen = 0
    /** This phone in the mesh. Feature #3: a worker can become the coordinator mid-session (failover). */
    private var node: MeshNode? = null
    private val coordinator: Coordinator? get() = node?.coordinator
    private val worker: Worker? get() = node?.worker
    private var role: Role? = null
    private var deviceName = ""
    /** Shown on the coordinator's screen so people can type it on their phones. Never logged. */
    private var pairingCode = ""
    private var requireApproval = false
    /** Multi-hop: this session links through relays too (see mesh-core hop). Always on in the simulator. */
    private var extendedRange = false
    private var rounds = 0
    private var executors: Executors? = null

    /** Group chat and files (multi-hop), this session. */
    private lateinit var chat: GroupChat
    private lateinit var speakers: SpeakerPlayer
    private lateinit var chatNotifier: ChatNotifier

    /** Per-job events for Flutter (start / task / done / error). Set by MainActivity; called on the main thread. */
    @Volatile var jobSink: ((Map<String, Any?>) -> Unit)? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var fractalTiles: List<FractalTile> = emptyList()
    /** The document scan in progress (to place each finished strip or page on the screen). */
    private var docScan: DocScanRun? = null
    @Volatile private var busy: String? = null
    private val logLines = ArrayDeque<String>()

    // ---- Feature #5: plugins ----
    /** Plugins installed on this phone (kept across sessions, in app storage). */
    private lateinit var plugins: PluginShelf
    /** This phone as a plugin publisher (its own signing key in the Android Keystore). */
    private lateinit var publisher: PluginPublisher
    private val catalog by lazy { publisher.catalog() }
    /** One WebView runtime per plugin code, shared with the simulated phones (they compute on this phone anyway). */
    private val webPlugins = java.util.concurrent.ConcurrentHashMap<String, WebPlugin>()
    /** A plugin another phone shared, checked and waiting for this phone's user to accept or decline. Mesh thread only. */
    private class Offer(val id: Int, val bytes: ByteArray, val sharedBy: String, val pkg: PluginPackage, val trusted: Boolean, val installedVersion: Int?)
    private val offers = mutableListOf<Offer>()
    private var offerSeq = 0

    // ---- Feature #9: trust controls ----
    /** What this phone's owner allows (kept across sessions). Read on every heartbeat, so changes apply within a second. */
    @Volatile private var trust = TrustPolicy()
    /** "What ran on my phone": every task executed here this session. */
    private var activity = ActivityLog(::clock)
    private var lastPaused: String? = null

    private fun prefs() = app.getSharedPreferences("trust", Context.MODE_PRIVATE)

    // ---- Feature #10: Relay ----
    private lateinit var relayRadio: RelayRadio
    /** The owner allows this phone to send texts for the group (off by default; kept across sessions). */
    @Volatile private var relaySender = false
    /** The group's outbox and positions as this phone last saw them (mesh thread). */
    private var relayBoard: RelayBoard? = null
    /** Simulator: which simulated phones have "signal" (they never send a real SMS). */
    private val simSignal = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** This phone offers to send texts right now: allowed by its owner, permission granted, mobile signal. */
    private fun canText() = relaySender && relayRadio.smsPermitted() && relayRadio.inService

    /** This phone's texting state for Relay, in the order the owner has to fix it. */
    private fun smsState() = when {
        !relayRadio.hasTelephony() -> "no_sms"
        !relayRadio.smsPermitted() -> "no_permission"
        !relaySender -> "off"
        !relayRadio.inService -> "no_signal"
        else -> "ready"
    }
    private const val SMS_STATE = "sms.state."

    /**
     * "Send a test text" on this phone: straight from this SIM to [to], no mesh involved, so the owner can check
     * permission, SIM and number before relying on it. The number and text are never logged.
     */
    suspend fun relayTest(to: String): String? {
        val number = to.filterNot { it == ' ' || it == '-' }
        if (!Relay.validNumber(number)) return "not a phone number"
        val error = relayRadio.sendSms(number, "PhoneNix test: this phone can send texts for the group.")
        log("MESH relay_test ok=${error == null}${error?.let { " error=${it.replace(' ', '_')}" } ?: ""}")
        return error
    }

    private fun loadTrust() = prefs().let { p ->
        TrustPolicy(
            pausedByUser = p.getBoolean("pausedByUser", false),
            batteryFloorPct = p.getInt("batteryFloorPct", 15),
            chargingOnly = p.getBoolean("chargingOnly", false),
            cpuCapPct = p.getInt("cpuCapPct", 100),
        )
    }

    /** The owner changed the trust settings (Flutter). Takes effect at the next heartbeat. */
    fun setTrust(m: Map<String, Any?>) {
        val t = TrustPolicy(
            pausedByUser = m["pausedByUser"] as? Boolean ?: trust.pausedByUser,
            batteryFloorPct = (m["batteryFloorPct"] as? Number)?.toInt() ?: trust.batteryFloorPct,
            chargingOnly = m["chargingOnly"] as? Boolean ?: trust.chargingOnly,
            cpuCapPct = (m["cpuCapPct"] as? Number)?.toInt() ?: trust.cpuCapPct,
        )
        trust = t
        prefs().edit().putBoolean("pausedByUser", t.pausedByUser).putInt("batteryFloorPct", t.batteryFloorPct)
            .putBoolean("chargingOnly", t.chargingOnly).putInt("cpuCapPct", t.cpuCapPct).apply()
        log("MESH trust paused_by_user=${t.pausedByUser} floor=${t.batteryFloorPct} charging_only=${t.chargingOnly} cap=${t.cpuCapPct}")
    }

    /** Android's thermal status (0 none … 6 shutdown); 0 where the API doesn't exist. */
    private fun thermal(): Int = if (android.os.Build.VERSION.SDK_INT >= 29) {
        (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus
    } else 0

    /** The coordinator's user removes a phone from the mesh for this session (feature #9). */
    fun ban(id: String) = scope.launch { coordinator?.ban(NodeId(id)) }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        trust = loadTrust()
        if (!::relayRadio.isInitialized) {
            relayRadio = RelayRadio(app, ::log).also { it.start() }
            relaySender = prefs().getBoolean("relaySender", false)
        }
        if (!::chat.isInitialized) chat = GroupChat(java.io.File(app.filesDir, "chat"))
        if (!::chatNotifier.isInitialized) chatNotifier = ChatNotifier(app)
        if (!::speakers.isInitialized) speakers = SpeakerPlayer(java.io.File(app.filesDir, "speakers"), scope, { node }, { env }, ::log)
        if (!::plugins.isInitialized) {
            plugins = PluginShelf(java.io.File(app.filesDir, "plugins"), ::webRuntime, log = ::log)
            publisher = PluginPublisher(app)
        }
    }

    private fun webRuntime(pkg: PluginPackage): WebPlugin = webPlugins.getOrPut(pkg.manifest.wasmSha256) { WebPlugin(app, pkg.wasm) }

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
        log("BENCH spike=mesh env=$env dev=$deviceName radio=$radio metric=$metric value=$value $extra".trim())

    private fun isEmulator() = android.os.Build.HARDWARE.let { it == "ranchu" || it == "goldfish" } ||
        android.os.Build.FINGERPRINT.contains("generic")

    private fun capabilities(): Capabilities {
        val bm = app.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val mem = ActivityManager.MemoryInfo().also {
            (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
        }
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val paused = trust.pauseReason(battery, bm.isCharging, thermal())
        if (paused != lastPaused && role != null) {
            note(if (paused == null) "info" else "warn", if (paused == null) "This phone shares again" else "This phone stopped taking work: $paused")
            lastPaused = paused
        }
        return Capabilities(
            cpuCores = Runtime.getRuntime().availableProcessors(),
            ramMb = mem.totalMem / (1024 * 1024),
            hasCamera = app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY),
            hasMic = app.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
            batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = bm.isCharging,
            netType = "nearby",
            kinds = (executors?.kinds() ?: listOf(TaskKinds.HASH)) + plugins.kinds() + listOfNotNull(TaskKinds.SMS.takeIf { canText() }) +
                // Not a task kind: tells the coordinator WHY this phone can or can't text (Relay shows it per phone).
                "${SMS_STATE}${smsState()}",
            paused = paused,
        )
    }


    /**
     * [simulated] = simulator mode (coordinator only): instead of Nearby, the coordinator and [simPhones] simulated phones
     * run on an in-process FakeNetwork. Tasks really execute (on this phone's CPU); simulated phones are made slower
     * with SlowedExecutor and the links get latency/bandwidth similar to what the spike measured. Labelled SIMULATED in
     * the UI and env=sim in every BENCH line, so its numbers can never be mistaken for real measurements.
     */
    fun start(
        role: Role, name: String, pairingCode: String, rounds: Int, requireApproval: Boolean, simulated: Boolean = false,
        nonDisruptive: Boolean = false,
        extendedRange: Boolean = false,
    ) {
        if (this.role != null) return
        endedReason = null
        this.extendedRange = extendedRange || simulated
        radio = if (nonDisruptive) "non_disruptive" else "balanced"
        this.role = role
        deviceName = name
        this.rounds = rounds
        this.pairingCode = pairingCode
        this.requireApproval = requireApproval && !simulated
        env = when {
            simulated -> "sim"
            isEmulator() -> "emulator"
            else -> "real"
        }
        sessionStart = clock()
        activity = ActivityLog(::clock)
        lastPaused = null
        eventsSeen = 0
        synchronized(timeline) { timeline.clear() }
        val secret = MeshSecret(pairingCode)
        val config = MeshConfig(requireApproval = this.requireApproval, extendedRange = this.extendedRange)
        chat.clear()
        speakers.clear()
        val ex = Executors(app, rounds)
        executors = ex
        ContextCompat.startForegroundService(app, Intent(app, MeshService::class.java))
        log("SETUP role=$role name=$name rounds=$rounds approval=${this.requireApproval} env=$env radio=$radio extended_range=${this.extendedRange}")
        note("info", if (simulated) "Simulator started: $SIM_PHONES simulated phones, plus ${SIM_FAR.name} out of range (reachable in hops)"
            else "Session started as ${role.name.lowercase()}${if (this.extendedRange) ", extended range" else ""}")
        scope.launch {
            val t: Transport = if (simulated) {
                // Links similar to the spike's measured real ones (RTT ~100-170 ms, 0.4-1.4 MB/s).
                val net = FakeNetwork(scope, ::clock, FakeNetwork.Config(latencyMeanMs = 60, latencyJitterMs = 30, bytesPerSecond = 700_000))
                simNet = net
                net.node(name)
            } else {
                NearbyTransport(app, name, ::log, nonDisruptive = nonDisruptive, extendedRange = this@MeshEngine.extendedRange).also { transport = it }
            }
            val n = MeshNode(
                // Every task run here is logged (feature #9) and paced by the owner's CPU cap.
                t, scope, secret, ::capabilities,
                activity.watch(dutyCycled(plugins.withBuiltIns(ex.byKind), { trust.effectiveCapPct(thermal()) }, ::clock)),
                config, ::clock, env, ::log,
                onTaskDone = ::onTaskDone,
                onPluginOffer = ::onPluginOffer,
                onTookOver = { term, lost ->
                    this@MeshEngine.role = Role.COORDINATOR
                    note("warn", "Coordinator $lost was lost: this phone took over (term $term)")
                },
                // In the simulator the coordinator pretends to be offline, so shared internet visibly goes through a
                // simulated phone (which really uses this phone's connection). The coordinator phone computes too.
                // Same for Relay: texts go out through a simulated phone (which never sends a real SMS).
                localCaps = if (simulated) ({ capabilities().let { c -> c.copy(kinds = c.kinds - TaskKinds.FETCH - TaskKinds.SMS) } }) else ::capabilities,
                smsSender = ::sendSms,
                onRelayBoard = { relayBoard = it },
                onRejoined = { ms ->
                    bench("failover_rejoin_ms", ms, "role=worker")
                    note("info", "Rejoined the mesh after the coordinator was lost (${"%.1f".format(ms / 1000.0)} s)")
                },
                onClosed = {
                    log("MESH mesh_closed_by_coordinator")
                    note("warn", "The coordinator closed the mesh for everyone")
                    // Nothing more to do here: stop, and the app goes back to the start screen and says why. Only an
                    // explicit close does this; losing the coordinator still means failover.
                    endedReason = "closed"
                    main.post { if (MeshEngine.role == Role.WORKER) stop() }
                },
                onHop = ::onHop,
            )
            node = n
            when (role) {
                Role.COORDINATOR -> n.startCoordinator()
                Role.WORKER -> n.startWorker()
            }
            simNet?.let { net -> simWorkers = startSimPhones(net, secret, config, ex) }
        }
    }

    /**
     * Simulated phones: same executors, slowed down by a factor; one of them has "internet" (if this phone does).
     * Multi-hop: [SIM_FAR] is out of this phone's radio range (and of every simulated phone but Sim-Fast), so it can only
     * reach the group by hopping through Sim-Fast. Its simulated user answers chat messages, so the round trip shows.
     */
    private fun startSimPhones(net: FakeNetwork, secret: MeshSecret, config: MeshConfig, ex: Executors): List<MeshNode> {
        net.outOfRange(deviceName, SIM_FAR.name)
        SIM_SPECS.filter { it.name != "Sim-Fast" }.forEach { net.outOfRange(it.name, SIM_FAR.name) }
        return (SIM_SPECS + SIM_FAR).map { spec -> simPhone(net, secret, config, ex, spec) }
    }

    private fun simPhone(net: FakeNetwork, secret: MeshSecret, config: MeshConfig, ex: Executors, spec: SimSpec): MeshNode =
        run {
            // Each simulated phone has its own (in-memory) plugins; it decides on offers by itself (see simOffer).
            val shelf = PluginShelf(null, { pkg -> SlowedExecutor(spec.slowdown, ::clock, webRuntime(pkg)) })
            val executors: Map<String, TaskExecutor> = shelf.withBuiltIns(ex.byKind.mapValues { (_, e) -> SlowedExecutor(spec.slowdown, ::clock, e) })
            simSignal.putIfAbsent(spec.name, spec.internet)
            val caps = {
                val kinds = ex.kinds().filter { it != TaskKinds.FETCH || spec.internet } + shelf.kinds() +
                    listOfNotNull(TaskKinds.SMS.takeIf { simSignal[spec.name] == true })
                Capabilities(spec.cores, spec.ramMb, hasCamera = true, hasMic = true, batteryPct = spec.battery,
                    charging = false, netType = "sim", kinds = kinds)
            }
            lateinit var self: MeshNode
            MeshNode(
                net.node(spec.name), scope, secret, caps, executors, config, ::clock, "sim", { log("SIM ${spec.name}: $it") },
                onPluginOffer = { pkg, from -> simOffer(spec, shelf, pkg, from) },
                // Simulated SMS: takes a moment, "fails" without signal, and never sends anything.
                smsSender = { m ->
                    delay(800)
                    if (simSignal[spec.name] == true) { log("SIM ${spec.name}: relay_sms_simulated id=${m.id}"); null } else "no signal"
                },
                onHop = { h, payload, hops -> if (spec === SIM_FAR) simFarAnswers(self, h, payload, hops) },
            ).also { self = it; it.startWorker() }
        }

    /** Sim-Far's simulated user acknowledges what reached it, so the two-hop round trip is visible. Says it's simulated. */
    private fun simFarAnswers(far: MeshNode, h: HopHeader, payload: ByteArray, hops: Int) {
        if (h.origin.startsWith("Sim-") || (h.kind != HopKinds.CHAT && h.kind != HopKinds.FILE)) return
        val what = if (h.kind == HopKinds.FILE) "your file ${h.meta["name"] ?: ""} (${payload.size / 1024} KB)" else "your message"
        scope.launch {
            delay(1_200)
            far.hopSend(HopKinds.CHAT, "(simulated user) Got $what, $hops hops away, via ${h.path.drop(1).joinToString(" > ").ifEmpty { "direct" }}.".encodeToByteArray())
        }
    }

    /** A simulated phone's "user": runs the same checks as a real phone, then accepts (or, on Sim-Slow, declines). */
    private fun simOffer(spec: SimSpec, shelf: PluginShelf, pkg: ByteArray, from: String) {
        when (val c = shelf.check(pkg)) {
            is PluginShelf.Check.Bad -> note("error", "${spec.name} rejected ${pluginLabel(c.name)} from $from: ${c.reason}")
            is PluginShelf.Check.Ok -> if (spec.acceptsPlugins) {
                shelf.install(pkg, trustPublisher = true)
                note("plugin", "${spec.name} (simulated user) installed \"${c.pkg.manifest.name}\"")
            } else {
                note("warn", "${spec.name} (simulated user) declined \"${c.pkg.manifest.name}\": it will get none of its tasks")
            }
        }
    }

    /** Simulator: switch a simulated phone's radio off (silently, like airplane mode) or back on. */
    fun simKill(name: String) = scope.launch {
        val net = simNet ?: return@launch
        net.kill(NodeId(name))
        note("error", "You switched off $name (simulated airplane mode)")
    }

    /** Simulator: give a simulated phone mobile signal, or take it away (Relay handover demo). */
    fun simSignal(name: String, on: Boolean) {
        if (simNet == null) return
        simSignal[name] = on
        note(if (on) "info" else "warn", if (on) "$name has signal now (simulated)" else "$name lost signal (simulated)")
    }

    // ---------------- Feature #10: Relay ----------------

    /** The owner allows (or stops) this phone sending texts for the group. Takes effect at the next heartbeat. */
    fun setRelaySender(on: Boolean) {
        relaySender = on
        prefs().edit().putBoolean("relaySender", on).apply()
        log("MESH relay_sender allowed=$on")
    }

    /**
     * Posts a check-in or SOS from this phone. With [withLocation] the phone's position is added (a fresh fix if one comes
     * within a few seconds). The number and the text are never logged.
     */
    fun relayPost(kind: String, text: String, to: String, withLocation: Boolean) = scope.launch {
        val n = node ?: return@launch
        val loc = if (withLocation) withContext(Dispatchers.Main) { relayRadio.locate() } else null
        val m = RelayMessage(
            id = "$deviceName-${System.currentTimeMillis()}-${Random.nextInt(1000)}", from = deviceName, kind = kind,
            text = text.trim().take(Relay.MAX_TEXT), to = to.filterNot { it == ' ' || it == '-' },
            lat = loc?.latitude, lon = loc?.longitude, accuracyM = loc?.accuracy?.toInt(), at = System.currentTimeMillis(),
        )
        log("MESH relay_post id=${m.id} kind=$kind located=${loc != null} accuracy_m=${m.accuracyM ?: -1}")
        n.relayPost(m)
    }

    /** Sends one Relay message as a real SMS from this phone (called by the mesh when this phone is the sender). */
    private suspend fun sendSms(m: RelayMessage): String? {
        if (!Relay.validNumber(m.to)) return "not a phone number"
        if (!relaySender) return "texting is off on this phone"
        val t0 = clock()
        val text = Relay.smsText(m, deviceName)
        val error = relayRadio.sendSms(m.to, text)
        log("MESH relay_sms id=${m.id} ok=${error == null} chars=${text.length} ms=${clock() - t0}${error?.let { " error=${it.replace(' ', '_')}" } ?: ""}")
        if (error == null) bench("relay_sms_send_ms", clock() - t0, "id=${m.id} chars=${text.length}")
        return error
    }

    private fun relayJson(): JSONObject {
        val b = relayBoard
        val mine = node?.unconfirmedRelay().orEmpty().filter { u -> b?.messages?.none { it.id == u.id } ?: true }
        return JSONObject()
            .put("messages", JSONArray(mine.map { u ->
                JSONObject().put("id", u.id).put("from", u.from).put("kind", u.kind).put("text", u.text)
                    .put("state", "unposted").put("attempts", 0).put("at", u.at)
            } + b?.messages.orEmpty().asReversed().map { s ->
                JSONObject().put("id", s.id).put("from", s.from).put("kind", s.kind).put("text", s.text).put("state", s.state)
                    .put("via", s.via ?: JSONObject.NULL).put("attempts", s.attempts).put("at", s.at).put("note", s.note ?: JSONObject.NULL)
            }))
            .put("positions", JSONArray(b?.positions.orEmpty().map { p ->
                JSONObject().put("phone", p.phone).put("lat", p.lat).put("lon", p.lon).put("accuracyM", p.accuracyM ?: JSONObject.NULL).put("at", p.at)
            }))
            .put("senders", JSONArray(b?.senders.orEmpty()))
            .put("sender", relaySender)
            .put("smsPermitted", relayRadio.smsPermitted())
            .put("locationPermitted", relayRadio.locationPermitted())
            .put("inService", relayRadio.inService)
            .put("hasTelephony", relayRadio.hasTelephony())
            .put("canText", canText())
            .put("simSignal", JSONObject(simSignal.toMap()))
    }

    fun simRevive(name: String) = scope.launch {
        val net = simNet ?: return@launch
        net.revive(NodeId(name))
        note("info", "You switched $name back on")
    }

    fun stop() {
        scope.coroutineContext.cancelChildren() // ends heartbeats, event collection and any running action
        speakers.clear()
        chatNotifier.clear()
        transport?.stop()
        transport = null
        simNet = null
        simWorkers = emptyList()
        node = null
        relayBoard = null
        simSignal.clear()
        executors?.speech?.shutdown()
        executors = null
        live = null
        sentenceRecordedAt.clear()
        offers.clear()
        webPlugins.values.forEach { it.close() } // frees the WebViews; a plugin gets a new one on its next task
        role = null
        busy = null
        app.stopService(Intent(app, MeshService::class.java))
        log("MESH stopped")
    }

    /** The coordinator's user approved / declined a phone that asked to join (see MeshConfig.requireApproval). */
    fun approve(id: String) = scope.launch { coordinator?.approve(NodeId(id)) }
    fun deny(id: String) = scope.launch { coordinator?.deny(NodeId(id)) }

    /**
     * The coordinator turns join approval on or off mid-session. Off admits the phones already waiting. The setting
     * travels in the roster, so whoever takes over after a failover keeps it.
     */
    fun setRequireApproval(on: Boolean) = scope.launch {
        val c = coordinator ?: return@launch
        if (simNet == null) requireApproval = on
        c.setRequireApproval(on)
        log("MESH approval required=$on")
        note("info", if (on) "New phones now need your approval to join" else "Approval turned off: phones join with the code alone")
    }

    /**
     * "Close mesh for everyone": the coordinator tells every phone the session is over (so nobody takes over), then
     * stops here. A short pause lets the message reach the phones before the radio goes off.
     */
    fun closeMesh(done: () -> Unit) = scope.launch {
        val c = coordinator
        if (c != null) {
            c.closeMesh()
            log("MESH mesh_closed workers=${c.peerIds().size}")
            delay(1000)
        }
        main.post { stop(); done() }
    }

    private class SimSpec(
        val name: String, val slowdown: Double, val cores: Int, val ramMb: Long, val battery: Int, val internet: Boolean,
        /** Its simulated user accepts plugin offers (one declines, to show that a phone without a plugin gets none of its tasks). */
        val acceptsPlugins: Boolean = true,
    )

    // Speeds mirror the spike's phones: one about as fast as the coordinator, one 1.5x and one 4x slower.
    private val SIM_SPECS = listOf(
        SimSpec("Sim-Fast", 1.0, 8, 8192, 82, internet = true),
        SimSpec("Sim-Mid", 1.5, 8, 4096, 64, internet = false),
        SimSpec("Sim-Slow", 4.0, 8, 4096, 41, internet = false, acceptsPlugins = false),
    )
    /** Out of the coordinator's range: reachable only by hopping through Sim-Fast (see startSimPhones). */
    private val SIM_FAR = SimSpec("Sim-Far", 1.5, 4, 3072, 57, internet = false, acceptsPlugins = false)
    private val SIM_PHONES get() = SIM_SPECS.size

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

    /**
     * Other phones only. The coordinator's own phone is in the mesh too (it computes), but the radio tests must not
     * ping it: those pings never come back, and each one waited out its timeout (found in the 3 Dec phone session).
     */
    private fun Coordinator.peerIds() = snapshot().filter { it.status == NodeStatus.ALIVE && !it.isLocal }.map { it.id }

    /** 100 small ping-pongs per worker. Summarise p50/p95 with tools/bench_summary.py. */
    fun rttTest() = action("RTT x100") {
        for (id in peerIds()) {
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
        for (id in peerIds()) {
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
        log("MESH soak_start minutes=$minutes workers=${peerIds().size}")
        while (clock() < end) {
            for (w in snapshot().filter { !it.isLocal }) {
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

    /**
     * Feature #5 spike: the same fractal tile via built-in Kotlin, the Chicory WebAssembly interpreter and the WebView's
     * WebAssembly engine, on this device only. Tagged with the real device type (not "sim"): the compute is real.
     */
    fun wasmBenchmark() {
        if (busy != null || role == null) return
        busy = "WASM benchmark"
        val devEnv = if (isEmulator()) "emulator" else "real"
        scope.launch {
            try {
                WasmBench.run(app, { metric, value, extra ->
                    log("BENCH spike=wasm env=$devEnv dev=$deviceName metric=$metric value=$value $extra")
                }, ::log)
            } catch (e: Exception) {
                log("MESH wasm_bench_failed error=${e.message}")
            } finally {
                busy = null
            }
        }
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

    // ---------------- Multi-hop: group chat and files ----------------

    /** A group packet for this phone (mesh thread). */
    private fun onHop(h: HopHeader, payload: ByteArray, hops: Int) {
        if (speakers.onPacket(h, payload)) return
        if (!chat.receive(h, payload, hops)) return
        log("MESH hop_delivered kind=${h.kind} from=${h.origin} hops=$hops bytes=${payload.size}")
        if (h.kind == HopKinds.FILE) note("info", "${h.origin} shared a file (${payload.size / 1024} KB, $hops ${if (hops == 1) "hop" else "hops"})")
        chatNotifier.onMessage(h.origin, if (h.kind == HopKinds.CHAT) payload.decodeToString().take(200) else "Shared ${GroupChat.safeName(h.meta["name"])}")
    }

    // ---------- Synced speakers (see SpeakerPlayer) ----------

    /** Coordinator: shares a track (null path = the built-in metronome). Null when shared, otherwise why not. */
    suspend fun speakerLoad(path: String?, name: String?): String? = withContext(meshDispatcher) { speakers.load(path, name) }
    suspend fun speakerPlay(): String? = withContext(meshDispatcher) { speakers.play() }
    fun speakerStop() = scope.launch { speakers.stop() }
    suspend fun speakerResume(fromMs: Long): String? = withContext(meshDispatcher) { speakers.play(fromMs) }
    suspend fun speakerPause(): String? = withContext(meshDispatcher) { speakers.pause() }
    suspend fun speakerSeek(toMs: Long): String? = withContext(meshDispatcher) { speakers.seek(toMs) }
    suspend fun speakerRepeat(on: Boolean): String? = withContext(meshDispatcher) { speakers.setRepeat(on) }
    fun speakerMute(on: Boolean) = speakers.mute(on)

    /** The app came to the front: chat messages are seen there, so the notification goes. */
    fun appOpened() { if (::chatNotifier.isInitialized) chatNotifier.clear() }

    fun sendChat(text: String) = scope.launch {
        val n = node ?: return@launch
        val body = text.trim().take(GroupChat.MAX_TEXT)
        if (body.isEmpty()) return@launch
        val h = n.hopSend(HopKinds.CHAT, body.encodeToByteArray())
        chat.sent(h, text = body)
        log("MESH hop_sent kind=chat bytes=${body.length} neighbours=${n.hop.ports().size}")
    }

    /** Shares a file with the whole group. Returns null when sent, otherwise why not. */
    suspend fun sendFile(path: String, name: String, mime: String): String? = withContext(meshDispatcher) {
        val n = node ?: return@withContext "not in a mesh"
        val f = java.io.File(path)
        if (f.length() > GroupChat.MAX_FILE_BYTES) return@withContext "files up to ${GroupChat.MAX_FILE_BYTES / (1024 * 1024)} MB"
        val bytes = withContext(Dispatchers.IO) { f.readBytes() }
        val safe = GroupChat.safeName(name)
        val h = n.hopSend(HopKinds.FILE, bytes, meta = mapOf("name" to safe, "mime" to mime, "size" to bytes.size.toString()))
        chat.sent(h, file = f, size = bytes.size.toLong())
        log("MESH hop_sent kind=file bytes=${bytes.size} neighbours=${n.hop.ports().size}")
        null
    }

    private fun hopJson(): JSONObject {
        val n = node ?: return JSONObject().put("extendedRange", extendedRange)
        val now = clock()
        return JSONObject()
            .put("extendedRange", extendedRange)
            .put("neighbours", JSONArray(n.hopNeighbours))
            .put("reachable", JSONArray(n.hop.reachable().map { r ->
                JSONObject().put("name", r.name).put("hops", r.hops).put("via", r.via).put("role", r.role ?: JSONObject.NULL)
                    .put("ageS", (now - r.lastSeen) / 1000.0)
            }))
            .put("forwarded", n.hop.forwarded)
    }

    // ---------------- Use cases ----------------

    private fun emit(event: Map<String, Any?>) {
        val sink = jobSink ?: return
        main.post { sink(event) }
    }

    /** Runs [job] across the mesh with start/done/error events; [onDone] turns raw results into a summary. */
    private fun runUseCase(label: String, job: MeshJob, meta: Map<String, Any?>, onDone: (List<ByteArray>, Long) -> Unit) {
        if (coordinator == null) return submitUseCase(label, job, meta, onDone)
        action(label) {
            note("job", "Started ${kindLabel(job.kind)}: ${job.inputs.size} tasks")
            emit(mapOf("type" to "start", "jobId" to job.id, "kind" to job.kind, "total" to job.inputs.size) + meta)
            val t0 = clock()
            try {
                val results = run(job)
                val ms = clock() - t0
                bench("${job.kind}_job_ms", ms, "tasks=${job.inputs.size} phones=${aliveIds().size}")
                onDone(results, ms)
                note("done", "${kindLabel(job.kind).replaceFirstChar { it.uppercase() }} finished in ${"%.1f".format(ms / 1000.0)} s")
                emit(mapOf("type" to "done", "jobId" to job.id, "kind" to job.kind, "ms" to ms,
                    "byPhone" to tasksCompletedBy().mapKeys { nameOf(it.key) }))
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "jobId" to job.id, "message" to (e.message ?: e.javaClass.simpleName)))
                throw e
            }
        }
    }

    /**
     * Feature #3: a job started on a WORKER phone. It goes to the coordinator, and results stream back here. If the
     * coordinator is lost, the job pauses and continues with whichever phone takes over (MeshNode resends what is missing).
     */
    private fun submitUseCase(label: String, job: MeshJob, meta: Map<String, Any?>, onDone: (List<ByteArray>, Long) -> Unit) {
        val n = node ?: return
        if (busy != null || worker?.state != Worker.State.ACTIVE) return
        busy = label
        scope.launch {
            note("job", "Started ${kindLabel(job.kind)} from this phone: ${job.inputs.size} tasks")
            emit(mapOf("type" to "start", "jobId" to job.id, "kind" to job.kind, "total" to job.inputs.size) + meta)
            val t0 = clock()
            val byPhone = mutableMapOf<String, Int>()
            try {
                val results = n.submit(job.id, listOf(Stage(job.kind)), job.inputs) { item, out, info ->
                    byPhone[info.phone] = (byPhone[info.phone] ?: 0) + 1
                    // After this phone took over, its own coordinator reports each tile (onTaskDone): don't send it twice.
                    if (coordinator == null) {
                        emitTask(job.id, item, info.phone, job.kind, out, info.computeMs, stage = 0, final = true,
                            startMs = info.startMs.takeIf { it >= 0 }, endMs = info.endMs, why = info.why)
                    }
                }
                val ms = clock() - t0
                bench("${job.kind}_job_ms", ms, "tasks=${job.inputs.size} submitted_from=worker")
                onDone(results, ms)
                note("done", "${kindLabel(job.kind).replaceFirstChar { it.uppercase() }} finished in ${"%.1f".format(ms / 1000.0)} s")
                emit(mapOf("type" to "done", "jobId" to job.id, "kind" to job.kind, "ms" to ms, "byPhone" to byPhone))
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "jobId" to job.id, "message" to (e.message ?: e.javaClass.simpleName)))
            } finally {
                busy = null
            }
        }
    }

    /**
     * Use case A. [kind] = the built-in renderer, or a fractal plugin ("plugin.<id>", feature #5): same tiles, but each
     * tile goes out in the plugin input format and only phones with that plugin installed get tasks.
     */
    fun fractalJob(width: Int, height: Int, tilesX: Int, tilesY: Int, maxIter: Int, kind: String = TaskKinds.MANDELBROT) {
        val tiles = Mandelbrot.tiles(width, height, tilesX, tilesY, maxIter = maxIter)
        fractalTiles = tiles
        val id = "fractal-${clock()}"
        val job = if (kind == TaskKinds.MANDELBROT) Mandelbrot.job(id, tiles) else MeshJob(id, kind, tiles.map(Mandelbrot::pluginInput))
        runUseCase(if (kind == TaskKinds.MANDELBROT) "Fractal" else "Plugin job", job, mapOf("width" to width, "height" to height)) { _, _ -> }
    }

    /**
     * Feature #5's flagship plugin: photos of pages become black-and-white scans.
     * - One page, on the mesh: cut into strips (about three per phone with the plugin) so every phone cleans part of
     *   it. Nice to watch, but a page is little work, so the radio can cost more than the split saves.
     * - Several pages, on the mesh: one whole page per task, so each phone cleans whole pages (real parallel work).
     * - [thisPhoneOnly]: the same whole-page tasks run one after another on this phone, through the same plugin
     *   runtime, with no radio: the baseline for "is the mesh faster?" (BENCH docscan_ms where=this_phone vs mesh).
     * - [searchable]: then text recognition on every finished page (step two, [readText]) and one searchable PDF.
     */
    fun docScanJob(paths: List<String>, thisPhoneOnly: Boolean, searchable: Boolean = false) {
        if (busy != null || paths.isEmpty()) return
        busy = if (thisPhoneOnly) "Document scan (this phone)" else "Document scan"
        scope.launch {
            val t0 = clock()
            val pages = try {
                withContext(Dispatchers.IO) { paths.map { PageImage.loadGray(it) } }
            } catch (e: Exception) {
                log("MESH docscan_load_failed error=${e.javaClass.simpleName}")
                emit(mapOf("type" to "error", "jobId" to "docscan", "message" to "Couldn't read one of the pictures"))
                busy = null
                return@launch
            }.map { DocScan.Page(it.pixels, it.width, it.height) }
            val dir = java.io.File(app.cacheDir, "docscan").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val stamp = clock()
            val previews = withContext(Dispatchers.IO) {
                pages.mapIndexed { i, p -> PageImage.savePng(p.gray, p.width, p.height, java.io.File(dir, "page-$stamp-$i.png")).path }
            }
            val phones = coordinator?.snapshot()?.count { it.status == NodeStatus.ALIVE && DocScan.KIND in it.caps.kinds } ?: 4
            val stripMode = pages.size == 1 && !thisPhoneOnly
            val strips = if (stripMode) DocScan.strips(pages[0].height, (phones * 3).coerceIn(3, 24)) else emptyList()
            val id = "docscan-$stamp"
            docScan = DocScanRun(id, pages, strips)
            val where = if (thisPhoneOnly) "this_phone" else "mesh"
            log("MESH docscan_prepared pages=${pages.size} strips=${strips.size} where=$where prepare_ms=${clock() - t0}")
            emit(mapOf("type" to "docscan_prepared", "jobId" to id, "mode" to if (stripMode) "strips" else "pages",
                "thisPhoneOnly" to thisPhoneOnly,
                "pages" to pages.indices.map { i -> mapOf("preview" to previews[i], "width" to pages[i].width, "height" to pages[i].height) }))
            val job = if (stripMode) DocScan.job(id, pages[0].gray, pages[0].width, pages[0].height, strips.size)
                else DocScan.pagesJob(id, pages)
            val finish: (List<ByteArray>, Long, Int) -> Unit = { results, ms, usedPhones ->
                val outputs = if (stripMode) listOf(DocScan.assemble(results)) else results
                val files = outputs.mapIndexed { i, out ->
                    PageImage.savePng(out, pages[i].width, pages[i].height, java.io.File(dir, "PhoneNix-scan-$stamp-${i + 1}.png"))
                }
                val px = pages.sumOf { it.width.toLong() * it.height }
                bench("docscan_ms", ms, "where=$where pages=${pages.size} megapixels=${"%.2f".format(px / 1e6)} " +
                    "tasks=${job.inputs.size} split=${if (stripMode) "strips" else "pages"} phones=$usedPhones")
                emit(mapOf("type" to "docscan", "jobId" to id, "paths" to files.map { it.path },
                    "kb" to files.sumOf { it.length() } / 1024, "ms" to ms, "thisPhoneOnly" to thisPhoneOnly, "phones" to usedPhones,
                    "searchable" to searchable))
                // Step two starts once this job has handed the mesh back (busy is cleared right after this callback,
                // and the mesh thread runs one coroutine at a time, so the launch below starts after that).
                if (searchable) scope.launch { readText(id, files, thisPhoneOnly, ms) }
            }
            busy = null // runUseCase / the local loop set it again for the job itself
            if (thisPhoneOnly) runHere(job, finish)
            else runUseCase("Document scan", job, emptyMap()) { results, ms -> finish(results, ms, phones) }
        }
    }

    /**
     * Document scanner step two: text recognition on every scanned page, one page per task, on the phones that can run
     * it (or one after another on this phone for the baseline), then one searchable PDF and a .txt next to it.
     * BENCH ocr_ms (recognition only) and scan_pdf_ms (scan + recognition + PDF, the whole wait) with where=mesh|this_phone.
     */
    private suspend fun readText(scanId: String, scans: List<java.io.File>, thisPhoneOnly: Boolean, scanMs: Long) {
        if (busy != null) return
        val where = if (thisPhoneOnly) "this_phone" else "mesh"
        busy = if (thisPhoneOnly) "Reading text (this phone)" else "Reading text"
        val id = "ocr-${clock()}"
        try {
            val pngs = withContext(Dispatchers.IO) { scans.map { it.readBytes() } }
            val job = Ocr.job(id, pngs)
            val phones = if (thisPhoneOnly) 1 else coordinator?.snapshot()?.count { it.status == NodeStatus.ALIVE && Ocr.KIND in it.caps.kinds } ?: 0
            emit(mapOf("type" to "start", "jobId" to id, "kind" to Ocr.KIND, "total" to pngs.size, "scanId" to scanId))
            note("job", "Started text recognition${if (thisPhoneOnly) " on this phone only" else ""}: ${pngs.size} pages")
            val t0 = clock()
            val results = if (thisPhoneOnly) {
                val exec = executors?.byKind?.get(Ocr.KIND)?.takeIf { Ocr.KIND in (executors?.kinds() ?: emptyList()) }
                    ?: error("Text recognition isn't available on this phone")
                pngs.mapIndexed { i, png ->
                    val start = clock()
                    exec.execute(png).also { out ->
                        emitTask(id, i, deviceName, Ocr.KIND, out, clock() - start, stage = 0, final = true, startMs = start - t0, endMs = clock() - t0)
                    }
                }
            } else meshRun(job)
            val ocrMs = clock() - t0
            val texts = results.map { runCatching { Ocr.decode(it) }.getOrNull() }
            val failed = texts.count { it == null || it.error != null }
            val words = texts.sumOf { it?.words ?: 0 }
            val stamp = scanId.removePrefix("docscan-")
            val dir = scans.first().parentFile!!
            val t1 = clock()
            val pdf = withContext(Dispatchers.IO) { DocPdf.write(scans, texts, java.io.File(dir, "PhoneNix-scan-$stamp.pdf")) }
            val plain = Ocr.plainText(texts.map { it ?: Ocr.PageText(0, 0, emptyList()) })
            val txt = withContext(Dispatchers.IO) { java.io.File(dir, "PhoneNix-scan-$stamp.txt").apply { writeText(plain) } }
            val pdfMs = clock() - t1
            val byPhone = if (thisPhoneOnly) mapOf(deviceName to pngs.size) else coordinator?.let { c -> c.tasksCompletedBy().mapKeys { c.nameOf(it.key) } } ?: emptyMap<String, Int>()
            // Phones that actually read a page (not just the ones able to): what the screen says.
            val readers = byPhone.count { it.value > 0 }.coerceAtLeast(1)
            bench("ocr_ms", ocrMs, "where=$where pages=${pngs.size} words=$words failed=$failed phones=$phones readers=$readers")
            bench("scan_pdf_ms", scanMs + ocrMs + pdfMs, "where=$where pages=${pngs.size} scan_ms=$scanMs ocr_ms=$ocrMs pdf_ms=$pdfMs phones=$phones")
            note("done", "Searchable PDF ready: ${pngs.size} pages, $words words, text read in ${"%.1f".format(ocrMs / 1000.0)} s")
            emit(mapOf("type" to "done", "jobId" to id, "kind" to Ocr.KIND, "ms" to ocrMs,
                "byPhone" to byPhone))
            emit(mapOf("type" to "docpdf", "jobId" to scanId, "pdf" to pdf.path, "txt" to txt.path, "pages" to pngs.size,
                "words" to words, "failed" to failed, "ocrMs" to ocrMs, "totalMs" to scanMs + ocrMs + pdfMs,
                "kb" to pdf.length() / 1024, "thisPhoneOnly" to thisPhoneOnly, "phones" to readers, "preview" to plain.take(1500)))
        } catch (e: Exception) {
            log("MESH ocr_failed error=${e.javaClass.simpleName}:${e.message}")
            emit(mapOf("type" to "error", "jobId" to id, "message" to (e.message ?: e.javaClass.simpleName)))
        } finally {
            busy = null
        }
    }

    /**
     * Runs [job] on the mesh from inside a coroutine that already holds [busy]: on the coordinator directly (its task
     * callback streams each result), on a worker through the coordinator (results stream back here).
     */
    private suspend fun meshRun(job: MeshJob): List<ByteArray> {
        coordinator?.let { c -> return c.run(job) }
        val n = node ?: error("Not in a mesh")
        return n.submit(job.id, listOf(Stage(job.kind)), job.inputs) { item, out, info ->
            if (coordinator == null) emitTask(job.id, item, info.phone, job.kind, out, info.computeMs, stage = 0, final = true,
                startMs = info.startMs.takeIf { it >= 0 }, endMs = info.endMs, why = info.why)
        }
    }

    /** Opens a finished PDF (or other file) in another app, or shares it; copied to Downloads/PhoneNix first. */
    fun publishFile(path: String, mime: String): android.net.Uri = PageImage.publish(app, java.io.File(path), mime)

    /** One document scan in progress: which pages, and the strips when one page is split (to place each result). */
    private class DocScanRun(val id: String, val pages: List<DocScan.Page>, val strips: List<DocScan.Strip>)

    /**
     * The "one phone" baseline: runs [job]'s tasks one after another on this phone with its installed plugin, no
     * radio. Emits the same start / task / done events as a mesh job, so the screen and the task chart show it too.
     */
    private fun runHere(job: MeshJob, finish: (List<ByteArray>, Long, Int) -> Unit) {
        val exec = plugins.executor(job.kind)
        if (exec == null) {
            emit(mapOf("type" to "error", "jobId" to job.id, "message" to "Install the plugin on this phone first"))
            return
        }
        busy = "Document scan (this phone)"
        scope.launch {
            note("job", "Started ${kindLabel(job.kind)} on this phone only: ${job.inputs.size} tasks")
            emit(mapOf("type" to "start", "jobId" to job.id, "kind" to job.kind, "total" to job.inputs.size))
            val t0 = clock()
            try {
                val results = job.inputs.mapIndexed { i, input ->
                    val start = clock()
                    val out = exec.execute(input)
                    emitTask(job.id, i, deviceName, job.kind, out, clock() - start, stage = 0, final = true,
                        startMs = start - t0, endMs = clock() - t0)
                    out
                }
                val ms = clock() - t0
                finish(results, ms, 1)
                note("done", "${kindLabel(job.kind).replaceFirstChar { it.uppercase() }} on this phone finished in ${"%.1f".format(ms / 1000.0)} s")
                emit(mapOf("type" to "done", "jobId" to job.id, "kind" to job.kind, "ms" to ms, "byPhone" to mapOf(deviceName to results.size)))
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "jobId" to job.id, "message" to (e.message ?: e.javaClass.simpleName)))
            } finally {
                busy = null
            }
        }
    }

    // ---------------- Media jobs: photo shrink, transcription, video shrink (see MediaWork) ----------------

    /**
     * Runs a prepared media job: on the mesh ([meshRun]) or, for the honest baseline, one task after another on this
     * phone with the same executor and no radio. Returns the results and which phone did how many.
     */
    private suspend fun runMedia(job: MeshJob, thisPhoneOnly: Boolean): Pair<List<ByteArray>, Map<String, Int>> {
        if (!thisPhoneOnly) {
            val out = meshRun(job)
            val by = coordinator?.let { c -> c.tasksCompletedBy().mapKeys { c.nameOf(it.key) } } ?: emptyMap<String, Int>()
            return out to by
        }
        val exec = executors?.byKind?.get(job.kind)?.takeIf { job.kind in (executors?.kinds() ?: emptyList()) }
            ?: error("This phone can't run this job")
        val t0 = clock()
        val out = job.inputs.mapIndexed { i, input ->
            val start = clock()
            exec.execute(input).also { o ->
                emitTask(job.id, i, deviceName, job.kind, o, clock() - start, stage = 0, final = true, startMs = start - t0, endMs = clock() - t0)
            }
        }
        return out to mapOf(deviceName to out.size)
    }

    /** Shared shape of the three media jobs: prepare (on this phone), share out, finish; events for the screen. */
    private fun mediaJob(
        label: String, kind: String, thisPhoneOnly: Boolean,
        prepare: suspend (id: String) -> MeshJob,
        finish: suspend (id: String, results: List<ByteArray>, prepMs: Long, runMs: Long, byPhone: Map<String, Int>) -> Map<String, Any?>,
    ) {
        if (busy != null) {
            emit(mapOf("type" to "error", "jobId" to kind, "message" to "The mesh is busy: ${busy}"))
            return
        }
        busy = if (thisPhoneOnly) "$label (this phone)" else label
        val id = "$kind-${clock()}"
        scope.launch {
            try {
                emit(mapOf("type" to "media", "stage" to "preparing", "jobId" to id, "kind" to kind))
                val t0 = clock()
                val job = withContext(Dispatchers.Default) { prepare(id) }
                val prepMs = clock() - t0
                emit(mapOf("type" to "start", "jobId" to id, "kind" to job.kind, "total" to job.inputs.size))
                note("job", "Started ${label.lowercase()}${if (thisPhoneOnly) " on this phone only" else ""}: ${job.inputs.size} tasks")
                val t1 = clock()
                val (results, byPhone) = runMedia(job, thisPhoneOnly)
                val runMs = clock() - t1
                val extra = withContext(Dispatchers.Default) { finish(id, results, prepMs, runMs, byPhone) }
                emit(mapOf("type" to "done", "jobId" to id, "kind" to job.kind, "ms" to runMs, "byPhone" to byPhone))
                emit(mapOf("type" to "media", "stage" to "done", "jobId" to id, "kind" to kind, "thisPhoneOnly" to thisPhoneOnly,
                    "prepMs" to prepMs, "runMs" to runMs, "phones" to byPhone.count { it.value > 0 }.coerceAtLeast(1)) + extra)
                note("done", "${label} finished in ${"%.1f".format((clock() - t0) / 1000.0)} s")
            } catch (e: Throwable) {
                log("MESH ${kind}_failed error=${e.javaClass.simpleName}")
                emit(mapOf("type" to "error", "jobId" to id, "message" to (e.message ?: e.javaClass.simpleName)))
            } finally {
                busy = null
            }
        }
    }

    private fun mediaDir(name: String) = java.io.File(app.cacheDir, name).apply { mkdirs() }

    /** Batch photo shrink: [paths] → JPEGs with the long side [maxSide], no metadata, faces blurred if asked. */
    fun shrinkJob(paths: List<String>, maxSide: Int, quality: Int, blurFaces: Boolean, thisPhoneOnly: Boolean) =
        mediaJob("Photo shrink", PhotoShrink.KIND, thisPhoneOnly,
            prepare = { id ->
                val photos = withContext(Dispatchers.IO) { paths.map { java.io.File(it).readBytes() } }
                PhotoShrink.job(id, PhotoShrink.Request(maxSide, quality, blurFaces = blurFaces), photos, paths.map(MediaWork::photoRotation))
            },
            finish = { id, results, prepMs, runMs, byPhone ->
                val dir = mediaDir("shrink").apply { listFiles()?.forEach { if (!it.name.startsWith(id)) it.delete() } }
                var inBytes = 0L
                var outBytes = 0L
                var failed = 0
                var faces = 0
                val files = results.mapIndexedNotNull { i, r ->
                    val (res, jpeg) = PhotoShrink.readResult(r)
                    inBytes += res.inBytes
                    faces += res.faces
                    if (res.error != null || jpeg.isEmpty()) { failed++; null }
                    else { outBytes += jpeg.size; java.io.File(dir, "$id-PhoneNix-${i + 1}.jpg").apply { writeBytes(jpeg) }.path }
                }
                val where = if (thisPhoneOnly) "this_phone" else "mesh"
                bench("shrink_ms", runMs, "where=$where photos=${paths.size} in_kb=${inBytes / 1024} out_kb=${outBytes / 1024} " +
                    "max_side=$maxSide quality=$quality blur=$blurFaces failed=$failed prep_ms=$prepMs phones=${byPhone.count { it.value > 0 }}")
                mapOf("paths" to files, "inBytes" to inBytes, "outBytes" to outBytes, "failed" to failed, "faces" to faces)
            })

    /** Long-recording transcription of the audio (or video) file at [path], in [lang] ("en" or "hi"). */
    fun transcribeJob(path: String, lang: String, thisPhoneOnly: Boolean) {
        var audioMs = 0L
        mediaJob("Transcription", Transcribe.kind(lang), thisPhoneOnly,
            prepare = { id ->
                val samples = MediaWork.decodeAudio(path)
                require(samples.isNotEmpty()) { "no sound found in this file" }
                audioMs = samples.size * 1000L / Transcribe.RATE
                val cuts = Transcribe.cuts(samples)
                log("MESH transcribe_prepared audio_ms=$audioMs pieces=${cuts.size - 1}")
                MeshJob(id, Transcribe.kind(lang), (0 until cuts.size - 1).map { i ->
                    Transcribe.task(Transcribe.Request(lang, cuts[i] * 1000L / Transcribe.RATE), MediaWork.toBytes(samples, cuts[i], cuts[i + 1]))
                })
            },
            finish = { id, results, prepMs, runMs, byPhone ->
                val pieces = results.map { Transcribe.decode(it) }
                val text = Transcribe.transcript(pieces)
                val words = pieces.sumOf { p -> p.text.split(' ').count { it.isNotBlank() } }
                val failed = pieces.count { it.error != null }
                val txt = java.io.File(mediaDir("transcribe"), "PhoneNix-transcript-${id.substringAfterLast('-')}.txt").apply { writeText(text) }
                val where = if (thisPhoneOnly) "this_phone" else "mesh"
                bench("transcribe_ms", runMs, "where=$where lang=$lang audio_ms=$audioMs pieces=${pieces.size} words=$words failed=$failed " +
                    "decode_ms=$prepMs phones=${byPhone.count { it.value > 0 }}")
                mapOf("txt" to txt.path, "audioMs" to audioMs, "words" to words, "failed" to failed,
                    "pieces" to pieces.map { mapOf("startMs" to it.startMs, "endMs" to it.endMs, "text" to it.text, "error" to it.error) })
            })
    }

    /** Video shrink: [path] re-encoded at [quality] bits per pixel per frame, segments shared across the phones. */
    fun videoShrinkJob(path: String, quality: Double, thisPhoneOnly: Boolean) {
        var src: MediaWork.Source? = null
        mediaJob("Video shrink", VideoShrink.KIND, thisPhoneOnly,
            prepare = { id ->
                val phones = coordinator?.snapshot()?.count { it.status == NodeStatus.ALIVE && VideoShrink.KIND in it.caps.kinds } ?: 3
                // About two segments per phone, so a slow phone holds up less of the end.
                val s = MediaWork.splitVideo(path, if (thisPhoneOnly) 4 else (phones * 2).coerceIn(2, 16), quality)
                src = s
                log("MESH vshrink_prepared segments=${s.tasks.size} in_kb=${s.inBytes / 1024} duration_ms=${s.durationUs / 1000} size=${s.width}x${s.height}")
                MeshJob(id, VideoShrink.KIND, s.tasks)
            },
            finish = { id, results, prepMs, runMs, byPhone ->
                val s = src!!
                val t = clock()
                val out = MediaWork.join(s, results, java.io.File(mediaDir("vshrink").apply { listFiles()?.forEach { it.delete() } }, "PhoneNix-video-${id.substringAfterLast('-')}.mp4"))
                val joinMs = clock() - t
                val where = if (thisPhoneOnly) "this_phone" else "mesh"
                bench("vshrink_ms", runMs, "where=$where segments=${results.size} in_kb=${s.inBytes / 1024} out_kb=${out.length() / 1024} " +
                    "duration_ms=${s.durationUs / 1000} size=${s.width}x${s.height} split_ms=$prepMs join_ms=$joinMs phones=${byPhone.count { it.value > 0 }}")
                mapOf("path" to out.path, "inBytes" to s.inBytes, "outBytes" to out.length(), "durationMs" to s.durationUs / 1000,
                    "width" to s.width, "height" to s.height, "joinMs" to joinMs, "segments" to results.size)
            })
    }

    /** Saves a finished photo or video to the phone's gallery (Pictures/PhoneNix or Movies/PhoneNix). */
    fun saveMedia(path: String): String? = runCatching { PageImage.saveToGallery(app, java.io.File(path)) }.getOrElse { it.message ?: "could not save" }

    /** Copies a finished scan to Pictures/PhoneNix. Returns null when saved, otherwise the reason. */
    fun saveScan(path: String): String? = runCatching { PageImage.saveToGallery(app, java.io.File(path)) }.getOrElse { "could not save" }

    // ---------------- Feature #5: plugin marketplace ----------------

    /** Another phone shared a plugin (mesh thread). Checked here first; only a plugin that passes is put to the user. */
    private fun onPluginOffer(bytes: ByteArray, sharedBy: String) {
        when (val c = plugins.check(bytes)) {
            is PluginShelf.Check.Bad -> {
                log("MESH plugin_rejected from=$sharedBy name=${c.name} reason=${c.reason.replace(' ', '_')}")
                note("error", "Rejected ${pluginLabel(c.name)} from $sharedBy: ${c.reason}")
            }
            is PluginShelf.Check.Ok -> {
                val m = c.pkg.manifest
                if (c.installedVersion == m.version) return note("info", "$sharedBy shared \"${m.name}\": already installed here")
                offers.removeAll { it.pkg.manifest.id == m.id }
                offers += Offer(++offerSeq, bytes, sharedBy, c.pkg, c.trusted, c.installedVersion)
                log("MESH plugin_offered from=$sharedBy id=${m.id} version=${m.version} publisher=${c.pkg.publisherFingerprint}")
                note("plugin", "$sharedBy offers the plugin \"${m.name}\" (passed all checks): install it?")
            }
        }
    }

    private fun pluginLabel(name: String?) = if (name == null) "a plugin" else "the plugin \"$name\""

    /** The user accepted (and so trusts the publisher fingerprint shown with the offer). */
    fun acceptPlugin(offerId: Int) = scope.launch {
        val o = offers.firstOrNull { it.id == offerId } ?: return@launch
        offers.remove(o)
        try {
            val p = plugins.install(o.bytes, trustPublisher = true)
            note("done", "Installed \"${p.manifest.name}\": this phone now offers it to the mesh")
        } catch (e: Exception) {
            note("error", "Could not install \"${o.pkg.manifest.name}\": ${e.message}")
        }
    }

    fun declinePlugin(offerId: Int) = scope.launch {
        val o = offers.firstOrNull { it.id == offerId } ?: return@launch
        offers.remove(o)
        note("info", "Declined \"${o.pkg.manifest.name}\": this phone won't run it")
    }

    fun removePlugin(id: String) = scope.launch {
        val name = plugins.plugins().firstOrNull { it.manifest.id == id }?.manifest?.name ?: id
        if (plugins.remove(id)) note("info", "Removed \"$name\": this phone gets no more of its tasks")
    }

    /** Shares an installed plugin on, exactly as received (the original publisher's signature stays valid). */
    fun sharePlugin(id: String) = scope.launch {
        val bytes = plugins.packageBytes(id) ?: return@launch
        share(bytes, "\"${plugins.plugins().first { it.manifest.id == id }.manifest.name}\"")
    }

    /**
     * Signs a catalog plugin with this phone's publisher key, installs it here (if it passes the same checks) and shares
     * it. [tamper] = security demo: one byte of the code is changed AFTER signing, and the copy is only shared.
     */
    fun publishPlugin(id: String, tamper: Boolean) = scope.launch {
        val item = catalog.firstOrNull { it.id == id } ?: return@launch
        val bytes = try {
            publisher.sign(id)
        } catch (e: Exception) {
            return@launch note("error", "Could not sign \"${item.name}\": ${e.message}")
        }
        if (tamper) {
            bytes[bytes.size - 10] = (bytes[bytes.size - 10] + 1).toByte() // inside the code, which comes last
            return@launch share(bytes, "a tampered copy of \"${item.name}\" (one byte changed after signing)")
        }
        plugins.trust(publisher.fingerprint) // this phone's own key
        when (val c = plugins.check(bytes)) {
            is PluginShelf.Check.Ok -> plugins.install(bytes, trustPublisher = true)
            is PluginShelf.Check.Bad -> note("warn", "This phone rejects \"${item.name}\" too (${c.reason}); shared anyway, so every phone shows it checks for itself")
        }
        share(bytes, "\"${item.name}\" (signed by this phone)")
    }

    private suspend fun share(bytes: ByteArray, what: String) {
        val n = node ?: return note("warn", "Start or join a mesh to share $what")
        val sent = n.sharePlugin(bytes)
        log("MESH plugin_share what=${what.replace(' ', '_')} bytes=${bytes.size} sent=$sent")
        note(if (sent) "plugin" else "warn", if (sent) "Shared $what with the mesh" else "Not connected: could not share $what")
    }

    private fun pluginName(kind: String) =
        plugins.plugins().firstOrNull { it.manifest.kind == kind }?.manifest?.name ?: kind.removePrefix(PLUGIN_PREFIX)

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

    // ---------------- Use case: live interpreter (feature #2) ----------------

    private var live: LiveInterpreter? = null
    /** When each sentence finished recording, to measure "spoken N ms after the speaker stopped". */
    private val sentenceRecordedAt = mutableMapOf<Int, Long>()

    /**
     * Starts the interpreter: listen → speech-to-text → translate → speak. [pins] = the phone name for each of the 4
     * stages (null = any phone with that ability). Runs until [stopInterpreter]. Progress arrives as "utterance" events.
     */
    fun startInterpreter(direction: String, pins: List<String?>) {
        val c = coordinator ?: return
        if (busy != null) return
        busy = "Interpreter"
        scope.launch {
            val dir = Interpreter.Direction.valueOf(direction)
            val id = "interpreter-${clock()}"
            sentenceRecordedAt.clear()
            note("job", "Interpreter started (${dir.from} → ${dir.to})")
            emit(mapOf("type" to "start", "jobId" to id, "kind" to "interpreter", "total" to 0))
            val li = LiveInterpreter(c, dir, pins[0], pins[3], pins[1], pins[2]) { _, _, _, _ -> } // UI events come from onTaskDone
            live = li
            try {
                li.start(id)
            } catch (e: Exception) {
                live = null
                busy = null
                emit(mapOf("type" to "error", "jobId" to id, "message" to (e.message ?: e.javaClass.simpleName)))
            }
        }
    }

    /** Stops at once (a sentence still being recorded or translated is dropped). */
    fun stopInterpreter() {
        scope.launch {
            live?.abort()
            live = null
            if (busy == "Interpreter") busy = null
            note("done", "Interpreter stopped")
        }
    }

    /**
     * Self-test with SYNTHETIC input: the mic phone renders a known sentence with its own text-to-speech instead of
     * recording, then the normal pipeline runs. Checks every phone's part without anyone speaking.
     */
    fun interpreterSelfTest(direction: String, pins: List<String?>) {
        val dir = Interpreter.Direction.valueOf(direction)
        val phrase = if (dir == Interpreter.Direction.HI_EN) "पानी कहाँ है" else "Please call a doctor"
        val req = Interpreter.ListenRequest(dir.from, dir.to, testPhrase = phrase)
        sentenceRecordedAt.clear()
        action("Interpreter self-test") {
            val id = "selftest-${clock()}"
            emit(mapOf("type" to "start", "jobId" to id, "kind" to "interpreter", "total" to 1))
            try {
                runPipeline(id, Interpreter.stages(dir, pins[0], pins[3], pins[1], pins[2]), listOf(Interpreter.encodeRequest(req)))
                emit(mapOf("type" to "done", "jobId" to id, "kind" to "interpreter", "ms" to 0L,
                    "byPhone" to tasksCompletedBy().mapKeys { nameOf(it.key) }))
            } catch (e: Exception) {
                emit(mapOf("type" to "error", "jobId" to id, "message" to (e.message ?: e.javaClass.simpleName)))
            }
        }
    }

    /** Downloads this phone's offline translation models (Hindi + English, ~30 MB each, internet needed once). */
    fun downloadTranslation() {
        executors?.speech?.downloadTranslation { ok, err ->
            note(if (ok) "done" else "error", if (ok) "Offline translation ready on this phone" else "Translation download failed: $err")
        }
    }

    private fun isInterpreterKind(kind: String) =
        kind == Interpreter.LISTEN || kind.startsWith("stt.") || kind.startsWith("translate.") || kind.startsWith("speak.")

    /** One interpreter stage finished: stream it to Flutter and log the latency once a sentence has been spoken. */
    private fun onInterpreterStage(d: StageDone) {
        val u = if (d.stage == 0) Interpreter.decodeAudio(d.output).first else Interpreter.decode(d.output)
        if (d.stage == 0) sentenceRecordedAt[d.item] = d.at
        if (d.isFinal && !u.isEmpty && u.error == null) {
            sentenceRecordedAt.remove(d.item)?.let { recorded ->
                bench("interpreter_latency_ms", d.at - recorded,
                    "from=${u.from} to=${u.to} audio_ms=${u.audioMs} stt_ms=${u.sttMs} translate_ms=${u.translateMs} speak_ms=${u.speakMs} synthetic=${u.synthetic}")
            }
        }
        emit(mapOf(
            "type" to "utterance", "jobId" to d.jobId, "sentence" to d.item, "stage" to d.stage, "phone" to d.phone,
            "kind" to d.kind, "final" to d.isFinal,
            "heard" to u.heard, "translated" to u.translated, "from" to u.from, "to" to u.to,
            "audioMs" to u.audioMs, "listenMs" to u.listenMs, "sttMs" to u.sttMs, "translateMs" to u.translateMs,
            "speakMs" to u.speakMs, "error" to u.error, "synthetic" to u.synthetic, "empty" to u.isEmpty,
            "computeMs" to d.computeMs, "startMs" to d.sentAt?.let { it - d.jobStartedAt }, "endMs" to d.at - d.jobStartedAt,
            "why" to whyMap(d.why),
        ))
    }

    // ---------------- Use case: sensing mesh + remote camera (feature #6) ----------------

    /** Shown on THIS phone whenever the mesh uses its mic or camera (privacy: never silent). */
    fun privacyNote(what: String) = note("privacy", "The mesh used this phone's $what")

    /** Every phone reads its noise level, light, motion and battery at the same time. */
    fun roomSnapshot(durationMs: Long) = action("Room snapshot") {
        val id = "snapshot-${clock()}"
        val t0 = clock()
        val raw = survey(id, Sensing.SENSE) { Sensing.encodeSense(Sensing.SenseRequest(durationMs)) }
        val readings = raw.mapValues { (_, b) -> b?.let(Sensing::decodeReading) }
        bench("snapshot_ms", clock() - t0, "phones=${readings.size} answered=${readings.values.count { it != null }} duration_ms=$durationMs")
        emit(mapOf(
            "type" to "sensing", "jobId" to id, "mode" to "snapshot", "ms" to (clock() - t0),
            "summary" to Sensing.summary(readings),
            "phones" to readings.map { (phone, r) ->
                mapOf("phone" to phone, "missing" to (r == null), "noiseDbfs" to r?.noiseDbfs, "lux" to r?.lux,
                    "motion" to r?.motion, "battery" to r?.batteryPct, "charging" to r?.charging, "error" to r?.error)
            },
        ))
    }

    /**
     * Photos from other phones' cameras. [phone] = one phone (remote camera), or null = every camera phone at the same
     * moment (synced capture): each is told to wait [leadMs] minus half its measured round trip, so the shots line up.
     * The true spread can't be measured from here (no shared clock); each phone reports how late its camera was.
     */
    fun capturePhotos(phone: String?, leadMs: Long) = action(if (phone == null) "Synced capture" else "Remote camera") {
        val id = "capture-${clock()}"
        val t0 = clock()
        val cameraPhones = snapshot().filter { it.status == NodeStatus.ALIVE && Sensing.CAMERA in it.caps.kinds }
            .filter { phone == null || it.name == phone }
        // Round trip to each phone: best of 3 pings (the coordinator's own camera needs no message: 0).
        val rtts = cameraPhones.associate { w -> w.name to if (w.isLocal) 0L else (1..3).mapNotNull { ping(w.id, timeoutMs = 2_000) }.minOrNull() }
        val delays = Sensing.syncDelays(rtts, leadMs)
        val raw = survey(id, Sensing.CAMERA) { name -> delays[name]?.let { Sensing.encodeCapture(Sensing.CaptureRequest(it)) } }
        val dir = java.io.File(app.cacheDir, "sensing").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val photos = raw.map { (name, b) ->
            val (info, jpeg) = b?.let(Sensing::decodePhoto) ?: (null to null)
            val path = jpeg?.takeIf { it.isNotEmpty() }?.let { java.io.File(dir, "$id-${name.filter(Char::isLetterOrDigit)}.jpg").apply { writeBytes(it) }.path }
            if (info != null && info.error == null) {
                bench("capture_late_ms", info.lateMs, "peer=$name open_ms=${info.openMs} delay_ms=${delays[name]} rtt_ms=${rtts[name]} kb=${(jpeg?.size ?: 0) / 1024} synced=${phone == null}")
            }
            mapOf("phone" to name, "missing" to (b == null), "path" to path, "width" to info?.width, "height" to info?.height,
                "openMs" to info?.openMs, "lateMs" to info?.lateMs, "rttMs" to rtts[name], "delayMs" to delays[name], "error" to info?.error)
        }
        emit(mapOf("type" to "sensing", "jobId" to id, "mode" to if (phone == null) "synced" else "remote",
            "ms" to (clock() - t0), "photos" to photos))
    }

    /** Plain words for a failed photo preparation (details go to the log). */
    private fun prepareError(e: Exception, blurFaces: Boolean): String =
        if (blurFaces) "Couldn't check the photos for faces, so nothing was sent." else "Can't read one of the photos."

    /** Faces blurred in each photo of the current photo job (job id, per photo), for its triage tags. */
    @Volatile private var photoFaces: Pair<String, List<Int>>? = null

    /**
     * Use case E + feature #4: photos picked/taken in Flutter arrive as file paths. Each is downscaled and, with
     * [blurFaces], its faces are pixelated HERE before anything goes on the radio. The blurred copies are written to the
     * cache and reported back ("prepared"), so the screen shows exactly what left this phone.
     */
    fun photoJob(paths: List<String>, blurFaces: Boolean) {
        if (busy != null || coordinator == null) return
        scope.launch {
            val t0 = clock()
            val prepared = try {
                withContext(Dispatchers.IO) { paths.map { Executors.prepareJpeg(it, blurFaces = blurFaces) } }
            } catch (e: Exception) {
                // Fail closed: if face detection breaks, nothing is sent.
                log("MESH photo_prepare_failed blur=$blurFaces error=${e.javaClass.simpleName}:${e.message}")
                emit(mapOf("type" to "error", "jobId" to "photos", "message" to prepareError(e, blurFaces)))
                return@launch
            }
            val jpegs = prepared.map { it.jpeg }
            val faces = prepared.map { it.faces }
            if (blurFaces) {
                val detectors = prepared.map { it.detector }.distinct().joinToString("+")
                bench("photo_blur_ms", clock() - t0, "photos=${paths.size} faces=${faces.sum()} detector=$detectors")
            }
            bench("photo_upload_kb", jpegs.sumOf { it.size }.toLong() / 1024, "photos=${jpegs.size}")
            val dir = java.io.File(app.cacheDir, "sent").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val stamp = clock()
            val sent = withContext(Dispatchers.IO) {
                jpegs.mapIndexed { i, b -> java.io.File(dir, "photo-$stamp-$i.jpg").apply { writeBytes(b) }.path }
            }
            emit(mapOf("type" to "prepared", "jobId" to "photos", "blurred" to blurFaces,
                "photos" to sent.indices.map { i -> mapOf("path" to sent[i], "faces" to faces[i]) }))
            val id = "photos-$stamp"
            photoFaces = id to faces
            runUseCase("Photo triage", PhotoAnalysis.job(id, jpegs), emptyMap()) { results, _ ->
                // Feature #4: the triage report, built from every photo's result once all are in.
                val rows = results.mapIndexed { i, b -> Triple(i + 1, PhotoAnalysis.decode(b), faces.getOrElse(i) { 0 }) }
                val tags = rows.map { Triage.tag(it.second, it.third).priority }
                log("MESH triage photos=${rows.size} urgent=${tags.count { it == Triage.Priority.URGENT }} high=${tags.count { it == Triage.Priority.HIGH }} faces=${faces.sum()}")
                emit(mapOf("type" to "triage", "jobId" to id, "report" to Triage.report(rows)))
            }
        }
    }

    /** Coordinator callback (mesh thread) for each finished task: decode by kind and stream it to Flutter. */
    /**
     * Coordinator callback (mesh thread) for every finished stage of every item. One-stage jobs (fractal, gateway, photos)
     * keep their old "task" events; pipeline stages also carry stage/kind/compute time for the live task chart.
     */
    private fun onTaskDone(d: StageDone) {
        if (isInterpreterKind(d.kind)) return onInterpreterStage(d)
        if (d.kind == Sensing.SENSE || d.kind == Sensing.CAMERA) return // results arrive as one "sensing" event
        emitTask(d.jobId, d.item, d.phone, d.kind, d.output, d.computeMs, d.stage, d.isFinal,
            d.sentAt?.let { it - d.jobStartedAt }, d.at - d.jobStartedAt, d.why)
    }

    /** Feature #8: "why this phone?" as plain maps for the platform channel. */
    private fun whyMap(w: Why?): Map<String, Any?>? = w?.let {
        mapOf("reason" to it.reason, "options" to it.options.map { o ->
            mapOf("phone" to o.phone, "estMs" to o.estMs, "note" to o.note, "chosen" to o.chosen)
        })
    }

    /**
     * [startMs]/[endMs]: when the task was sent / its result arrived, in ms since the job started (feature #8, the live
     * task chart); startMs null = it arrived without being sent (e.g. handed over after a failover).
     */
    private fun emitTask(
        jobId: String, item: Int, phone: String, kind: String, output: ByteArray, computeMs: Long, stage: Int, final: Boolean,
        startMs: Long? = null, endMs: Long? = null, why: Why? = null,
    ) {
        val base = mapOf(
            "type" to "task", "jobId" to jobId, "taskId" to item, "phone" to phone,
            "stage" to stage, "kind" to kind, "computeMs" to computeMs, "final" to final,
            "startMs" to startMs, "endMs" to endMs, "why" to whyMap(why),
        )
        val extra: Map<String, Any?> = when {
            // Document scanner: a finished strip of the one page, or a whole page (one byte per pixel, 0 or 255).
            kind == DocScan.KIND -> docScan?.takeIf { it.id == jobId }?.let { run ->
                if (run.strips.isNotEmpty()) run.strips.getOrNull(item)?.let { s ->
                    mapOf("x" to 0, "y" to s.y, "w" to run.pages[0].width, "h" to s.rows, "pixels" to output, "page" to 0)
                } else run.pages.getOrNull(item)?.let { p ->
                    mapOf("x" to 0, "y" to 0, "w" to p.width, "h" to p.height, "pixels" to output, "page" to item)
                }
            } ?: emptyMap()
            // Fractal plugins (feature #5) return tiles in the same format as the built-in renderer.
            kind == TaskKinds.MANDELBROT || kind.startsWith(PLUGIN_PREFIX) -> fractalTiles.getOrNull(item)?.let { t ->
                mapOf("x" to t.x, "y" to t.y, "w" to t.w, "h" to t.h, "pixels" to output)
            } ?: emptyMap()
            kind == TaskKinds.LABEL -> mapOf("result" to output.decodeToString()) + triageMap(jobId, item, output)
            kind == Ocr.KIND -> runCatching { Ocr.decode(output) }.getOrNull()?.let { t ->
                mapOf("page" to item, "words" to t.words, "error" to t.error)
            } ?: emptyMap()
            kind == TaskKinds.FETCH -> mapOf("result" to output.decodeToString())
            // Media jobs: a short summary of each finished task for the live list (never the media itself).
            kind == PhotoShrink.KIND -> runCatching { PhotoShrink.readResult(output).first }.getOrNull()?.let { r ->
                mapOf("result" to "${r.inBytes}|${r.outBytes}|${r.faces}|${r.error ?: ""}")
            } ?: emptyMap()
            kind.startsWith("transcribe.") -> runCatching { Transcribe.decode(output) }.getOrNull()?.let { p ->
                mapOf("result" to (p.error?.let { "Error: $it" } ?: p.text))
            } ?: emptyMap()
            kind == VideoShrink.KIND -> runCatching { VideoShrink.readResult(output).first }.getOrNull()?.let { e ->
                mapOf("result" to (e.error?.let { "Error: $it" } ?: "${e.samples.size} frames"))
            } ?: emptyMap()
            else -> emptyMap()
        }
        emit(base + extra)
    }

    /** Feature #4: this photo's triage priority and reasons (rules in mesh-core Triage). */
    private fun triageMap(jobId: String, item: Int, output: ByteArray): Map<String, Any?> {
        val faces = photoFaces?.takeIf { it.first == jobId }?.second?.getOrNull(item) ?: 0
        val t = runCatching { Triage.tag(PhotoAnalysis.decode(output), faces) }.getOrNull() ?: return emptyMap()
        return mapOf("priority" to t.priority.name, "reasons" to t.reasons)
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
                    .put("paused", w.caps.paused ?: JSONObject.NULL)
            )
        }
        coordinator?.let { c -> // turn new coordinator events into timeline lines
            val evs = c.events
            while (eventsSeen < evs.size) describe(c, evs[eventsSeen++])?.let { (type, text) -> note(type, text, evs[eventsSeen - 1].at) }
        }
        val pending = JSONArray()
        coordinator?.pendingJoins()?.forEach { p ->
            pending.put(JSONObject().put("id", p.id.v).put("name", p.name).put("verifyCode", p.verifyCode).put("cores", p.caps.cpuCores))
        }
        val held = worker?.heldData()
        val log = synchronized(logLines) { JSONArray(logLines.toList()) }
        JSONObject()
            .put("role", role?.name ?: JSONObject.NULL)
            .put("ended", endedReason ?: JSONObject.NULL)
            .put("name", deviceName)
            .put("busy", busy ?: JSONObject.NULL)
            .put("connected", worker?.connectedTo != null)
            .put("tasksExecuted", worker?.tasksExecuted ?: 0)
            .put("workers", workers)
            .put("simulated", simNet != null)
            .put("env", env)
            .put("timeline", synchronized(timeline) { JSONArray(timeline.toList()) })
            .put("pendingJoins", pending)
            .put("pairingCode", if (role == Role.COORDINATOR) pairingCode else JSONObject.NULL)
            .put("requireApproval", coordinator?.requireApproval ?: requireApproval)
            .put("workerState", worker?.state?.name ?: JSONObject.NULL)
            .put("verifyCode", worker?.verifyCode ?: JSONObject.NULL)
            .put("lastError", worker?.lastError ?: JSONObject.NULL)
            .put("heldResults", held?.cachedResults ?: 0)
            .put("heldBytes", held?.cachedBytes ?: 0)
            .put("runningTasks", held?.running ?: 0)
            .put("translationReady", executors?.speech?.translationAvailable ?: false)
            .put("translationDownloading", executors?.speech?.translationDownloading ?: false)
            .put("myKinds", JSONArray((executors?.kinds() ?: emptyList()) + plugins.kinds()))
            .put("plugins", JSONArray(plugins.plugins().map { p ->
                JSONObject().put("id", p.manifest.id).put("name", p.manifest.name).put("version", p.manifest.version)
                    .put("description", p.manifest.description).put("kind", p.manifest.kind)
                    .put("publisher", p.publisherFingerprint).put("bytes", p.wasm.size)
                    .put("mine", p.publisherFingerprint == publisher.fingerprint)
            }))
            .put("pluginOffers", JSONArray(offers.map { o ->
                JSONObject().put("offerId", o.id).put("id", o.pkg.manifest.id).put("name", o.pkg.manifest.name)
                    .put("version", o.pkg.manifest.version).put("description", o.pkg.manifest.description)
                    .put("publisher", o.pkg.publisherFingerprint).put("trusted", o.trusted).put("sharedBy", o.sharedBy)
                    .put("bytes", o.pkg.wasm.size).put("installedVersion", o.installedVersion ?: JSONObject.NULL)
            }))
            .put("pluginCatalog", JSONArray(catalog.map { c ->
                JSONObject().put("id", c.id).put("name", c.name).put("description", c.description).put("unsafeDemo", c.unsafeDemo)
            }))
            .put("publisherFingerprint", publisher.fingerprint)
            .put("trust", JSONObject().put("pausedByUser", trust.pausedByUser).put("batteryFloorPct", trust.batteryFloorPct)
                .put("chargingOnly", trust.chargingOnly).put("cpuCapPct", trust.cpuCapPct))
            .put("pausedReason", lastPaused ?: JSONObject.NULL)
            .put("relay", relayJson())
            .put("hop", hopJson())
            .put("chat", chat.json())
            .put("speakers", speakers.json())
            .put("thermal", thermal())
            .put("inUse", JSONArray((activity.running().mapNotNull { k ->
                when (k) {
                    Interpreter.LISTEN, Sensing.SENSE -> "microphone"
                    Sensing.CAMERA -> "camera"
                    else -> null
                }
            } + listOfNotNull("microphone".takeIf { VoiceRecorder.recording })).distinct()))
            .put("ranHere", JSONArray(activity.entries().takeLast(60).asReversed().map { e ->
                JSONObject().put("t", (e.at - sessionStart) / 1000.0).put("what", kindLabel(e.kind)).put("ms", e.ms)
                    .put("ok", e.ok).put("error", e.error ?: JSONObject.NULL)
            }))
            .put("tasksRunHere", activity.entries().size)
            .put("banned", JSONArray(coordinator?.bannedNames?.toList() ?: emptyList<String>()))
            .put("log", log)
            .toString()
    }

    // ---------------- Timeline ----------------

    private fun note(type: String, text: String, at: Long = clock()) {
        val line = JSONObject().put("t", (at - sessionStart) / 1000.0).put("type", type).put("text", text)
        synchronized(timeline) {
            timeline.addLast(line)
            while (timeline.size > 200) timeline.removeFirst() // enough for an exported session report
        }
    }

    private fun kindLabel(kind: String) = when (kind) {
        TaskKinds.MANDELBROT -> "fractal"
        in plugins.kinds() -> "plugin \"${pluginName(kind)}\""
        TaskKinds.FETCH -> "shared internet"
        TaskKinds.LABEL -> "photo triage"
        Ocr.KIND -> "text recognition"
        PhotoShrink.KIND -> "photo shrink"
        VideoShrink.KIND -> "video shrink"
        Transcribe.kind("en"), Transcribe.kind("hi") -> "transcription"
        TaskKinds.HASH -> "hash job"
        Sensing.SENSE -> "room snapshot (mic level, light, motion)"
        Sensing.CAMERA -> "camera photo"
        Interpreter.LISTEN -> "listening"
        else -> when {
            kind.startsWith("stt.") -> "speech-to-text (${kind.removePrefix("stt.")})"
            kind.startsWith("translate.") -> "translation (${kind.removePrefix("translate.")})"
            kind.startsWith("speak.") -> "speech (${kind.removePrefix("speak.")})"
            kind.startsWith(PLUGIN_PREFIX) -> "plugin ${kind.removePrefix(PLUGIN_PREFIX)}"
            else -> kind
        }
    }

    /** Plain-language line for the timeline: (type, text). Types drive the icon/colour in Flutter. */
    private fun describe(c: Coordinator, e: CoordinatorEvent): Pair<String, String>? = when (e) {
        is CoordinatorEvent.WorkerJoined -> "join" to "${c.nameOf(e.node)} joined the mesh"
        is CoordinatorEvent.JoinRequested -> "join" to "${e.name} asks to join (code ${e.verifyCode})"
        is CoordinatorEvent.JoinDenied -> "warn" to "${c.nameOf(e.node)} was denied"
        is CoordinatorEvent.NodeSuspect -> "warn" to "${c.nameOf(e.node)} went quiet: suspect"
        is CoordinatorEvent.NodeDead -> "error" to "${c.nameOf(e.node)} declared dead; ${e.reassigned} task(s) moved to other phones"
        is CoordinatorEvent.RecoveryComplete -> "done" to "All work from ${c.nameOf(e.node)} recovered"
        is CoordinatorEvent.TaskRetried -> "warn" to "Task ${e.taskId} re-sent to ${c.nameOf(e.node)} (attempt ${e.attempt})"
        is CoordinatorEvent.TaskSpeculated -> "info" to "Task ${e.taskId}: backup copy on ${c.nameOf(e.copyOn)} (slow: ${c.nameOf(e.original)})"
        is CoordinatorEvent.DuplicateResult -> null // expected after backups; not interesting to watch
        is CoordinatorEvent.Rejected -> "error" to "Rejected a message from ${c.nameOf(e.peer)}: ${e.reason}"
        is CoordinatorEvent.JobCompleted -> null // the use case adds its own "finished in" line
        is CoordinatorEvent.NoCapablePhone -> "warn" to "Waiting: no phone can run ${kindLabel(e.kind)} right now"
        is CoordinatorEvent.PinFallback -> "warn" to "${e.pinTo} is gone: its ${kindLabel(e.kind)} stage moved to another phone"
        is CoordinatorEvent.TaskFailed -> "error" to "Task ${e.taskId} failed on ${c.nameOf(e.node)}: ${e.error}"
        is CoordinatorEvent.JobFailed -> "error" to "Job stopped: ${e.reason}"
        is CoordinatorEvent.Banned -> "error" to "You removed ${e.name} from the mesh: it can't rejoin this session"
        is CoordinatorEvent.Paused -> if (e.reason == null) "info" to "${e.name} shares again" else "warn" to "${e.name} paused: ${e.reason}"
    }

    const val TILES = 24
    private const val PLUGIN_PREFIX = "plugin."
}
