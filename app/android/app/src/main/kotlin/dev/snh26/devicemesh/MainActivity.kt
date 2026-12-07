package dev.snh26.devicemesh

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.app.ActivityCompat
import dev.snh26.devicemesh.engine.MeshEngine
import dev.snh26.devicemesh.engine.VoiceRecorder
import dev.snh26.devicemesh.engine.PageImage
import dev.snh26.devicemesh.engine.Role
import dev.snh26.devicemesh.engine.missing
import dev.snh26.devicemesh.engine.nearbyRuntimePermissions
import dev.snh26.devicemesh.engine.permissionGroups
import dev.snh26.devicemesh.engine.radioState
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Bridge between Flutter (all UI) and the native mesh engine.
 * - MethodChannel "dev.snh26.devicemesh/engine": commands (start, stop, run job, diagnostics, status).
 * - EventChannel  "dev.snh26.devicemesh/state": the engine state as a JSON string, twice a second.
 */
class MainActivity : FlutterActivity() {
    private var voicePlayer: android.media.MediaPlayer? = null
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var stateJob: Job? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MeshEngine.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // demos and soak tests need the screen on
        Log.i("SETUP", "SETUP app=devicemesh model=${Build.MANUFACTURER}_${Build.MODEL} sdk=${Build.VERSION.SDK_INT}")
        val messenger = flutterEngine.dartExecutor.binaryMessenger

        MethodChannel(messenger, "dev.snh26.devicemesh/engine").setMethodCallHandler { call, result ->
            when (call.method) {
                "status" -> {
                    val r = radioState(this)
                    result.success(
                        mapOf(
                            "missingPermissions" to missing(this, nearbyRuntimePermissions()),
                            "permissions" to permissionStatus(),
                            "bluetooth" to r.bluetooth, "wifi" to r.wifi, "location" to r.location,
                            "model" to Build.MODEL, "sdk" to Build.VERSION.SDK_INT,
                        )
                    )
                }
                // One permission group at a time ("nearby" by default), so each prompt matches what the user tapped.
                "requestPermissions" -> {
                    val group = call.argument<String>("group") ?: "nearby"
                    val ask = missing(this, permissionGroups()[group].orEmpty())
                    if (ask.isNotEmpty()) {
                        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
                        prefs.edit().putStringSet("permAsked", prefs.getStringSet("permAsked", emptySet())!! + group).apply()
                        ActivityCompat.requestPermissions(this, ask.toTypedArray(), 1)
                    }
                    result.success(null) // Dart re-polls "status"
                }
                // After two refusals Android stops showing the prompt; the only way left is the app's settings page.
                "openAppSettings" -> {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                    result.success(null)
                }
                // Feature #10: asked only when the person uses Relay (texting / adding their position).
                "requestRelayPermissions" -> {
                    val wanted = when (call.argument<String>("what")) {
                        "sms" -> listOf(android.Manifest.permission.SEND_SMS)
                        else -> listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    }
                    val ask = missing(this, wanted)
                    if (ask.isNotEmpty()) ActivityCompat.requestPermissions(this, ask.toTypedArray(), 2)
                    result.success(null) // the state stream shows the new permission within half a second
                }
                "setRelaySender" -> { MeshEngine.setRelaySender(call.argument<Boolean>("on")!!); result.success(null) }
                "relayPost" -> {
                    MeshEngine.relayPost(call.argument("kind")!!, call.argument<String>("text") ?: "", call.argument("to")!!,
                        call.argument<Boolean>("withLocation") ?: true)
                    result.success(null)
                }
                "simSignal" -> { MeshEngine.simSignal(call.argument("name")!!, call.argument<Boolean>("on")!!); result.success(null) }
                "openRadioSettings" -> {
                    startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                    result.success(null)
                }
                "start" -> {
                    val role = Role.valueOf(call.argument<String>("role")!!)
                    MeshEngine.start(
                        role, call.argument("name")!!, call.argument("pairingCode")!!, call.argument("rounds")!!,
                        call.argument<Boolean>("requireApproval") ?: true,
                        simulated = call.argument<Boolean>("simulated") ?: false,
                        nonDisruptive = call.argument<Boolean>("nonDisruptive") ?: false,
                        extendedRange = call.argument<Boolean>("extendedRange") ?: false,
                    )
                    result.success(null)
                }
                "stop" -> { MeshEngine.stop(); result.success(null) }
                // Multi-hop group chat and files.
                "sendChat" -> { MeshEngine.sendChat(call.argument("text")!!); result.success(null) }
                "sendFile" -> uiScope.launch {
                    result.success(MeshEngine.sendFile(call.argument("path")!!, call.argument("name")!!, call.argument("mime")!!))
                }
                "speakerLoad" -> uiScope.launch { result.success(MeshEngine.speakerLoad(call.argument("path"), call.argument("name"))) }
                "speakerPlay" -> uiScope.launch { result.success(MeshEngine.speakerPlay()) }
                "speakerStop" -> { MeshEngine.speakerStop(); result.success(null) }
                "relayTest" -> uiScope.launch { result.success(MeshEngine.relayTest(call.argument<String>("to") ?: "")) }
                "speakerResume" -> uiScope.launch { result.success(MeshEngine.speakerResume(call.argument<Number>("fromMs")?.toLong() ?: 0L)) }
                "speakerPause" -> uiScope.launch { result.success(MeshEngine.speakerPause()) }
                "speakerSeek" -> uiScope.launch { result.success(MeshEngine.speakerSeek(call.argument<Number>("toMs")?.toLong() ?: 0L)) }
                "speakerRepeat" -> uiScope.launch { result.success(MeshEngine.speakerRepeat(call.argument<Boolean>("on") == true)) }
                "speakerMute" -> { MeshEngine.speakerMute(call.argument<Boolean>("on") == true); result.success(null) }
                "pickAudio" -> pickAudio(result)
                "closeMesh" -> { MeshEngine.closeMesh { result.success(null) } }
                "setRequireApproval" -> { MeshEngine.setRequireApproval(call.argument<Boolean>("on")!!); result.success(null) }
                "docScanJob" -> {
                    MeshEngine.docScanJob(call.argument("paths")!!, call.argument<Boolean>("thisPhoneOnly") ?: false,
                        call.argument<Boolean>("searchable") ?: false)
                    result.success(null)
                }
                "saveScan" -> { result.success(MeshEngine.saveScan(call.argument("path")!!)) }
                "saveMedia" -> { result.success(MeshEngine.saveMedia(call.argument("path")!!)) }
                "shrinkJob" -> {
                    MeshEngine.shrinkJob(call.argument<List<String>>("paths")!!, call.argument<Int>("maxSide") ?: 1600,
                        call.argument<Int>("quality") ?: 80, call.argument<Boolean>("blurFaces") == true, call.argument<Boolean>("thisPhoneOnly") == true)
                    result.success(null)
                }
                "transcribeJob" -> {
                    MeshEngine.transcribeJob(call.argument("path")!!, call.argument("lang") ?: "en", call.argument<Boolean>("thisPhoneOnly") == true)
                    result.success(null)
                }
                "videoShrinkJob" -> {
                    MeshEngine.videoShrinkJob(call.argument("path")!!, call.argument<Number>("quality")?.toDouble() ?: 0.1,
                        call.argument<Boolean>("thisPhoneOnly") == true)
                    result.success(null)
                }
                // Voice messages in the chat: one at a time, played on this phone only.
                "playAudio" -> {
                    voicePlayer?.release()
                    voicePlayer = runCatching {
                        android.media.MediaPlayer().apply { setDataSource(call.argument<String>("path")); prepare(); start() }
                    }.getOrNull()
                    result.success(voicePlayer?.duration)
                }
                "stopAudio" -> { voicePlayer?.release(); voicePlayer = null; result.success(null) }
                "recordStart" -> result.success(VoiceRecorder.start(this, call.argument("name") ?: "voice-${System.currentTimeMillis()}"))
                "recordStop" -> result.success(VoiceRecorder.stop()?.let { (f, ms) -> mapOf("path" to f.path, "ms" to ms) })
                "approve" -> { MeshEngine.approve(call.argument("id")!!); result.success(null) }
                // UI preferences (theme, onboarding done, device name): plain key/value, kept across launches.
                "getUiPrefs" -> {
                    val p = getSharedPreferences("ui", MODE_PRIVATE)
                    result.success(mapOf(
                        "themeMode" to p.getString("themeMode", "dark"),
                        "onboarded" to p.getBoolean("onboarded", false),
                        "deviceName" to p.getString("deviceName", null),
                        "relayTo" to p.getString("relayTo", ""),
                        "savedGroup" to p.getString("savedGroup", null),
                    ))
                }
                "setUiPref" -> {
                    val key = call.argument<String>("key")!!
                    val e = getSharedPreferences("ui", MODE_PRIVATE).edit()
                    when (val v = call.argument<Any>("value")) {
                        is Boolean -> e.putBoolean(key, v)
                        is String -> e.putString(key, v)
                        null -> e.remove(key)
                    }
                    e.apply()
                    result.success(null)
                }
                "ban" -> { MeshEngine.ban(call.argument("id")!!); result.success(null) }
                "setTrust" -> { MeshEngine.setTrust(call.arguments as Map<String, Any?>); result.success(null) }
                "deny" -> { MeshEngine.deny(call.argument("id")!!); result.success(null) }
                "simKill" -> { MeshEngine.simKill(call.argument("name")!!); result.success(null) }
                "simRevive" -> { MeshEngine.simRevive(call.argument("name")!!); result.success(null) }
                "meshJob" -> { MeshEngine.meshJob(); result.success(null) }
                "localJob" -> { MeshEngine.localJob(); result.success(null) }
                "wasmBenchmark" -> { MeshEngine.wasmBenchmark(); result.success(null) }
                "rttTest" -> { MeshEngine.rttTest(); result.success(null) }
                "throughputTest" -> { MeshEngine.throughputTest(); result.success(null) }
                "soakTest" -> { MeshEngine.soakTest(call.argument<Int>("minutes") ?: 10); result.success(null) }
                "acceptPlugin" -> { MeshEngine.acceptPlugin(call.argument("offerId")!!); result.success(null) }
                "declinePlugin" -> { MeshEngine.declinePlugin(call.argument("offerId")!!); result.success(null) }
                "removePlugin" -> { MeshEngine.removePlugin(call.argument("id")!!); result.success(null) }
                "sharePlugin" -> { MeshEngine.sharePlugin(call.argument("id")!!); result.success(null) }
                "publishPlugin" -> {
                    MeshEngine.publishPlugin(call.argument("id")!!, call.argument<Boolean>("tamper") ?: false)
                    result.success(null)
                }
                "fractalJob" -> {
                    MeshEngine.fractalJob(
                        call.argument("width")!!, call.argument("height")!!,
                        call.argument("tilesX")!!, call.argument("tilesY")!!, call.argument("maxIter")!!,
                        call.argument<String>("kind") ?: "mandelbrot",
                    )
                    result.success(null)
                }
                "gatewayJob" -> { MeshEngine.gatewayJob(call.argument("requests")!!); result.success(null) }
                "shareText" -> {
                    // Feature #4: the triage report goes out through any app the user picks (SMS, a messenger) once
                    // there is signal. Android's share sheet: no extra library, nothing sent without the user's tap.
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, call.argument<String>("text")!!)
                    startActivity(Intent.createChooser(send, call.argument<String>("title") ?: "Send"))
                    result.success(null)
                }
                // Document scanner: the searchable PDF (or its .txt), copied to Downloads/PhoneNix, then opened in a PDF app or
                // shared through the share sheet (nothing is sent without the user's tap). Returns null or the reason.
                "openFile", "shareFile" -> result.success(runCatching {
                    val mime = call.argument<String>("mime")!!
                    val uri = MeshEngine.publishFile(call.argument("path")!!, mime)
                    val intent = if (call.method == "openFile") Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                        // ClipData carries the read grant through the chooser to the app the user picks.
                        else Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                            .apply { clipData = android.content.ClipData.newRawUri("", uri) }
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), call.argument<String>("title") ?: "Send")
                    startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    null
                }.getOrElse { e -> if (e is android.content.ActivityNotFoundException) "no app on this phone can open it" else e.message ?: "could not open" })
                "saveTextFile" -> result.success(runCatching {
                    PageImage.saveToDownloads(this, call.argument("name")!!, call.argument("mime")!!, call.argument("text")!!)
                }.getOrElse { "could not save" })
                "photoJob" -> { MeshEngine.photoJob(call.argument("paths")!!, call.argument<Boolean>("blurFaces") ?: true); result.success(null) }
                "startInterpreter" -> {
                    MeshEngine.startInterpreter(call.argument("direction")!!, call.argument<List<String?>>("pins")!!)
                    result.success(null)
                }
                "stopInterpreter" -> { MeshEngine.stopInterpreter(); result.success(null) }
                "interpreterSelfTest" -> {
                    MeshEngine.interpreterSelfTest(call.argument("direction")!!, call.argument<List<String?>>("pins")!!)
                    result.success(null)
                }
                "downloadTranslation" -> { MeshEngine.downloadTranslation(); result.success(null) }
                "roomSnapshot" -> { MeshEngine.roomSnapshot(call.argument<Int>("durationMs")!!.toLong()); result.success(null) }
                "capturePhotos" -> {
                    MeshEngine.capturePhotos(call.argument("phone"), call.argument<Int>("leadMs")!!.toLong())
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        }

        EventChannel(messenger, "dev.snh26.devicemesh/state").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                stateJob?.cancel()
                stateJob = uiScope.launch {
                    while (isActive) {
                        events.success(MeshEngine.snapshot())
                        delay(500)
                    }
                }
            }

            override fun onCancel(arguments: Any?) {
                stateJob?.cancel()
            }
        })

        // Per-job events (start / task / done / error), pushed as they happen. Tile pixels travel as byte arrays.
        EventChannel(messenger, "dev.snh26.devicemesh/jobs").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                MeshEngine.jobSink = { events.success(it) }
            }

            override fun onCancel(arguments: Any?) {
                MeshEngine.jobSink = null
            }
        })
    }

    /**
     * Per group: "granted", "ask" (a prompt will show) or "blocked" (refused for good: only Settings can change it).
     * "blocked" = asked before, still refused, and Android no longer offers a rationale, i.e. it won't prompt again.
     */
    private fun permissionStatus(): Map<String, String> {
        val asked = getSharedPreferences("ui", MODE_PRIVATE).getStringSet("permAsked", emptySet())!!
        return permissionGroups().mapValues { (group, perms) ->
            val missing = missing(this, perms)
            when {
                missing.isEmpty() -> "granted"
                group in asked && missing.none { ActivityCompat.shouldShowRequestPermissionRationale(this, it) } -> "blocked"
                else -> "ask"
            }
        }
    }

    /** Synced speakers: the system file picker (no storage permission needed), copied into the app's cache. */
    private var audioResult: MethodChannel.Result? = null

    private fun pickAudio(result: MethodChannel.Result) {
        audioResult?.success(null)
        audioResult = result
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"), REQ_AUDIO,
        )
    }

    @Deprecated("FlutterActivity is not an AndroidX ComponentActivity, so this is the way to get a picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_AUDIO) return
        val result = audioResult ?: return
        audioResult = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return result.success(null)
        uiScope.launch {
            val picked = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "track"
                    val out = java.io.File(cacheDir, "picked-audio").apply { delete() }
                    contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
                    mapOf("path" to out.path, "name" to name, "bytes" to out.length())
                }.getOrNull()
            }
            result.success(picked)
        }
    }

    private companion object {
        const val REQ_AUDIO = 4107
    }

    override fun onResume() {
        super.onResume()
        MeshEngine.appOpened()
    }

    override fun onDestroy() {
        uiScope.cancel() // the mesh session itself lives on in MeshEngine + MeshService
        super.onDestroy()
    }
}
