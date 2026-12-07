package dev.snh26.devicemesh.engine

import android.media.AudioAttributes
import android.media.MediaPlayer
import dev.snh26.mesh.MeshNode
import dev.snh26.mesh.hop.HopHeader
import dev.snh26.mesh.sync.Metronome
import dev.snh26.mesh.sync.PlayPlan
import dev.snh26.mesh.sync.SpeakerKinds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * Synced speakers on one phone. The coordinator sends the track to every phone (multi-hop TRACK packet), then a
 * [PlayPlan]: "start at coordinator time T". Each phone converts T to its own clock with the group clock
 * (mesh-core SpeakerClock), starts its player then, and twice a second compares where the player is with where it
 * should be: a small gap is closed by nudging the playback speed ([PlayPlan.speedFor]), only a big one by a seek
 * (MediaPlayer seeks are too coarse for small fixes). Each phone reports its error to the coordinator, which shows it.
 *
 * Player controls (coordinator): pause (STOP with the position, so play resumes there), seek (a new plan from that
 * position), repeat (a new plan on the same timeline, which each phone adopts without restarting its player).
 * Mute is per phone and never leaves it.
 *
 * The error measured here is the player's reported position against the plan. It does not include each phone's
 * speaker output delay, which Android does not report reliably.
 */
class SpeakerPlayer(
    private val dir: File,
    private val scope: CoroutineScope,
    private val node: () -> MeshNode?,
    private val env: () -> String,
    private val log: (String) -> Unit,
) {
    private class Track(val id: String, val name: String, val file: File, val durationMs: Long, val from: String)
    private class Stat(val state: String, val errorMs: Long?, val boundMs: Long?, val at: Long)

    private var track: Track? = null
    private var plan: PlayPlan? = null
    private var player: MediaPlayer? = null
    private var follow: Job? = null
    private var state = "idle"
    private var lastErrorMs: Long? = null
    private var seeks = 0
    /** Where play stopped on a pause (every phone keeps it, so a worker can show "paused"). */
    private var pausedAtMs: Long? = null
    /** Loop the track: on for the metronome, off for a song, switchable by the coordinator. */
    private var repeat = true
    /** This phone only: keep in step silently. */
    private var muted = false
    /** Coordinator: each phone's last report (written on the mesh thread, read by the 2 Hz snapshot). */
    private val stats = java.util.concurrent.ConcurrentHashMap<String, Stat>()

    fun clear() {
        stopLocal()
        track = null
        plan = null
        stats.clear()
        pausedAtMs = null
        muted = false
        dir.listFiles()?.forEach { it.delete() }
    }

    // ---------- Coordinator ----------

    /** Shares a track with the group: an audio file, or the built-in metronome when [path] is null. */
    suspend fun load(path: String?, name: String?): String? {
        val n = node() ?: return "not in a mesh"
        if (n.coordinator == null) return "only the coordinator chooses the track"
        val bytes = withContext(Dispatchers.IO) { if (path == null) Metronome.wav() else File(path).readBytes() }
        if (bytes.size > GroupChat.MAX_FILE_BYTES) return "tracks up to ${GroupChat.MAX_FILE_BYTES / (1024 * 1024)} MB"
        val id = UUID.randomUUID().toString().take(8)
        val title = if (path == null) "Metronome (120 bpm)" else GroupChat.safeName(name)
        val t = save(id, title, bytes, n.name) ?: return "this phone can't play that file"
        stopLocal()
        track = t
        plan = null
        pausedAtMs = null
        repeat = path == null
        stats.clear()
        n.hopSend(SpeakerKinds.TRACK, bytes, meta = mapOf("id" to id, "name" to title, "duration" to "${t.durationMs}"))
        log("MESH speaker_track id=$id bytes=${bytes.size} duration_ms=${t.durationMs}")
        return null
    }

    suspend fun play(fromMs: Long = 0): String? {
        val n = node() ?: return "not in a mesh"
        val t = track ?: return "choose a track first"
        val now = n.coordinatorTime() ?: return "not synced yet"
        val p = PlayPlan(t.id, now + PlayPlan.LEAD_MS, fromMs.coerceIn(0, maxOf(0, t.durationMs - 1)), t.durationMs, loop = repeat)
        n.hopSend(SpeakerKinds.PLAY, meta = p.meta())
        log("MESH speaker_play track=${t.id} lead_ms=${PlayPlan.LEAD_MS} from_ms=${p.fromMs} loop=$repeat")
        pausedAtMs = null
        apply(p)
        return null
    }

    /** Stops every phone and remembers where, so [play] (resume) carries on from there. */
    suspend fun pause(): String? {
        val n = node() ?: return "not in a mesh"
        val at = positionNow() ?: return "nothing is playing"
        n.hopSend(SpeakerKinds.STOP, meta = mapOf("at" to "$at"))
        plan = null
        pausedAtMs = at
        stopLocal()
        return null
    }

    /** Playing: every phone jumps there together (a new plan). Paused: resume will start there. */
    suspend fun seek(toMs: Long): String? {
        val t = track ?: return "choose a track first"
        val to = toMs.coerceIn(0, maxOf(0, t.durationMs - 1))
        if (plan == null) {
            pausedAtMs = to
            return null
        }
        return play(to)
    }

    /**
     * Repeat on or off. While playing, the group gets a new plan on the same timeline (starting now, from where it is),
     * which each phone adopts without touching its player ([apply]), so nothing is heard.
     */
    suspend fun setRepeat(on: Boolean): String? {
        repeat = on
        val n = node() ?: return null
        val old = plan ?: return null
        val now = n.coordinatorTime() ?: return null
        val pos = old.positionAt(now) ?: return null
        val p = PlayPlan(old.trackId, now, pos, old.durationMs, loop = on)
        n.hopSend(SpeakerKinds.PLAY, meta = p.meta())
        apply(p)
        return null
    }

    suspend fun stop() {
        node()?.hopSend(SpeakerKinds.STOP)
        plan = null
        pausedAtMs = null
        stopLocal()
    }

    /** This phone only: silent but still in step, so unmuting is instant. */
    fun mute(on: Boolean) {
        muted = on
        val v = if (on) 0f else 1f
        runCatching { player?.setVolume(v, v) }
    }

    // ---------- Every phone ----------

    /** A speakers packet from the group; returns false for anything else. */
    fun onPacket(h: HopHeader, payload: ByteArray): Boolean {
        when (h.kind) {
            SpeakerKinds.TRACK -> scope.launch {
                val id = h.meta["id"] ?: return@launch
                val t = withContext(Dispatchers.IO) { save(id, h.meta["name"] ?: "track", payload, h.origin) }
                if (t == null) {
                    state = "can't play this file"
                    return@launch
                }
                stopLocal()
                track = t
                state = "ready"
                log("MESH speaker_track_received id=$id bytes=${payload.size} from=${h.origin}")
                plan?.takeIf { it.trackId == id }?.let { apply(it) } // the PLAY overtook the track
            }
            SpeakerKinds.PLAY -> PlayPlan.from(h.meta)?.let { p -> scope.launch { pausedAtMs = null; apply(p) } }
            SpeakerKinds.STOP -> scope.launch {
                plan = null
                pausedAtMs = h.meta["at"]?.toLongOrNull()
                stopLocal()
            }
            SpeakerKinds.STAT -> stats[h.origin] = Stat(
                h.meta["state"] ?: "?", h.meta["err"]?.toLongOrNull(), h.meta["bound"]?.toLongOrNull(), System.currentTimeMillis(),
            )
            else -> return false
        }
        return true
    }

    private fun save(id: String, name: String, bytes: ByteArray, from: String): Track? {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() } // one track at a time
        val f = File(dir, "$id-${GroupChat.safeName(name)}").apply { writeBytes(bytes) }
        val duration = runCatching {
            MediaPlayer().run {
                setDataSource(f.path)
                prepare()
                duration.toLong().also { release() }
            }
        }.getOrNull() ?: return null
        return Track(id, name, f, duration, from)
    }

    private suspend fun apply(p: PlayPlan) {
        val old = plan
        plan = p
        val n0 = node()
        val now0 = n0?.coordinatorTime()
        if (player != null && state == "playing" && old != null && old.trackId == p.trackId && now0 != null) {
            // Same timeline (only repeat changed): keep the player going; the follow loop reads the new plan.
            val a = old.positionAt(now0)
            val b = p.positionAt(now0)
            if (a != null && b != null && abs(a - b) < PlayPlan.CORRECT_ABOVE_MS) {
                runCatching { player?.isLooping = p.loop }
                return
            }
        }
        val t = track
        if (t == null || t.id != p.trackId) {
            state = "waiting for the track"
            return
        }
        val n = node() ?: return
        stopLocal()
        val localStart = n.toLocalTime(p.startAtMs)
        if (localStart == null) {
            state = "not synced yet"
            return
        }
        val mp = withContext(Dispatchers.IO) {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                setDataSource(t.file.path)
                isLooping = p.loop
                if (muted) setVolume(0f, 0f)
                prepare()
            }
        }
        player = mp
        state = "starting"
        seeks = 0
        follow = scope.launch {
            val wait = localStart - n.localTime()
            if (wait > 0) delay(wait)
            // Late (the PLAY arrived after the moment, or preparing took long): join in at the right place.
            val late = n.localTime() - localStart
            val pos = p.positionAt(p.startAtMs + maxOf(0, late)) ?: return@launch
            if (late > PlayPlan.CORRECT_ABOVE_MS) mp.seekTo(pos, MediaPlayer.SEEK_CLOSEST)
            mp.start()
            state = "playing"
            log("BENCH env=${env()} metric=speaker_start_late_ms value=$late track=${t.id}")
            var tick = 0
            var speed = 1f
            var lastSeek = n.localTime()
            while (isActive) {
                delay(500)
                val now = n.coordinatorTime() ?: continue
                val cur = plan ?: break // the plan can be swapped for one on the same timeline (repeat on/off)
                val expected = cur.positionAt(now) ?: break
                val err = PlayPlan.error(mp.currentPosition.toLong(), expected, cur.durationMs, cur.loop)
                lastErrorMs = err
                if (abs(err) > PlayPlan.SEEK_ABOVE_MS && n.localTime() - lastSeek > 5_000) {
                    // Far off (e.g. the phone was busy): jump, then let it settle before judging again.
                    mp.seekTo(expected, MediaPlayer.SEEK_CLOSEST)
                    seeks++
                    lastSeek = n.localTime()
                } else {
                    // Close: nudge the speed (pitch kept) so the gap closes smoothly, with no jump to hear.
                    val s = PlayPlan.speedFor(err)
                    if (s != speed) runCatching { mp.playbackParams = mp.playbackParams.setSpeed(s).setPitch(1f) }.onSuccess { speed = s }
                }
                val bound = n.speakerClock.sync.best?.errorBoundMs ?: 0
                if (tick % 2 == 0) {
                    log("BENCH env=${env()} metric=speaker_error_ms value=$err sync_bound_ms=$bound speed=$speed seeks=$seeks track=${t.id}")
                }
                if (n.coordinator == null && tick % 4 == 0) {
                    n.hopSend(SpeakerKinds.STAT, meta = mapOf("state" to state, "err" to "$err", "bound" to "$bound"))
                }
                tick++
            }
            state = "ended"
        }
    }

    private fun stopLocal() {
        follow?.cancel()
        follow = null
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        lastErrorMs = null
        if (track != null) state = "ready"
    }

    /** Where the group's plan is now; the start position before the start moment, null when it has ended. */
    private fun positionNow(): Long? {
        val p = plan ?: return null
        val now = node()?.coordinatorTime() ?: return p.fromMs
        return if (now < p.startAtMs) p.fromMs else p.positionAt(now)
    }

    fun json(): JSONObject {
        val n = node()
        val o = JSONObject().put("state", state).put("seeks", seeks)
        lastErrorMs?.let { o.put("errorMs", it) }
        n?.speakerClock?.sync?.best?.let { o.put("syncBoundMs", it.errorBoundMs) }
        o.put("synced", n?.coordinatorTime() != null)
        track?.let { o.put("track", JSONObject().put("id", it.id).put("name", it.name).put("durationMs", it.durationMs).put("from", it.from)) }
        val pos = positionNow()
        o.put("playing", pos != null)
        o.put("paused", plan == null && pausedAtMs != null)
        o.put("positionMs", pos ?: pausedAtMs ?: if (plan != null) track?.durationMs ?: 0 else 0)
        o.put("repeat", plan?.loop ?: repeat)
        o.put("muted", muted)
        val now = System.currentTimeMillis()
        o.put("phones", JSONArray(stats.entries.sortedBy { it.key }.map { (name, s) ->
            JSONObject().put("name", name).put("state", s.state).put("ageS", (now - s.at) / 1000.0)
                .apply { s.errorMs?.let { put("errorMs", it) }; s.boundMs?.let { put("syncBoundMs", it) } }
        }))
        return o
    }
}
