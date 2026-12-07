package dev.snh26.devicemesh.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import dev.snh26.mesh.job.Interpreter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.math.sqrt

/**
 * The phone-side abilities behind the live interpreter (feature #2), all offline:
 * - microphone with simple silence detection ([record]),
 * - speech-to-text with Vosk ([recognize]; models bundled in the APK, unpacked once),
 * - translation with ML Kit ([translate]; language models downloaded once per phone),
 * - speech with Android's TextToSpeech ([speak]).
 * Each ability is advertised to the mesh only once it is actually ready on this phone (see [kinds]).
 */
class Speech(private val ctx: Context, private val log: (String) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val models = mutableMapOf<String, Model>() // "hi" / "en" -> loaded Vosk model
    @Volatile private var translationReady = false
    @Volatile var translationDownloading = false
        private set
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    /** Languages TTS can speak, checked ONCE at start-up. Why: isLanguageAvailable() switches the shared engine's
     *  language, and asking it on every heartbeat (2 Hz) broke a synthesis that was running at the same time. */
    @Volatile private var speakLangs: Set<String> = emptySet()
    private val ttsLock = Mutex()
    private val pending = mutableMapOf<String, CompletableDeferred<Unit>>()

    fun init() {
        // Vosk: copy each bundled model out of the APK once (StorageService skips it if the uuid file is unchanged).
        for (lang in listOf("hi", "en")) {
            StorageService.unpack(ctx, "vosk-$lang", "model-$lang",
                { model ->
                    synchronized(models) { models[lang] = model }
                    log("MESH speech_model_ready lang=$lang")
                    warmUp("stt_$lang") { recognize(ByteArray(Interpreter.SAMPLE_RATE), lang) } // 0.5 s of silence
                },
                { e -> log("MESH speech_model_failed lang=$lang error=${e.message}") })
        }
        scope.launch { refreshTranslationReady() }
        startTts(attempt = 1)
    }

    /**
     * Connects to the phone's text-to-speech engine, retrying: if Android had frozen the engine and the phone is busy
     * (e.g. loading the speech models), the first connection can time out (seen on the emulator).
     */
    private fun startTts(attempt: Int) {
        tts = TextToSpeech(ctx) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) speakLangs = setOfNotNull("en".takeIf { speakable(Locale.US) }, "hi".takeIf { speakable(HINDI) })
            log("MESH tts_ready ok=$ttsReady langs=${speakLangs.joinToString(",")} attempt=$attempt")
            if (!ttsReady && attempt < 3) scope.launch {
                tts?.shutdown()
                delay(5_000L * attempt)
                startTts(attempt + 1)
            }
        }.also { it.setOnUtteranceProgressListener(progress) }
    }

    fun shutdown() {
        tts?.shutdown()
        synchronized(translators) { translators.values.forEach { it.close() }; translators.clear() }
        synchronized(models) { models.values.forEach { it.close() }; models.clear() }
    }

    /** Abilities this phone can offer right now (re-read with every heartbeat). */
    fun kinds(): List<String> = buildList {
        if (hasMic()) add(Interpreter.LISTEN)
        synchronized(models) { models.keys.forEach { add(Interpreter.stt(it)) } }
        if (translationReady) {
            add(Interpreter.translate("hi", "en"))
            add(Interpreter.translate("en", "hi"))
        }
        if (ttsReady) speakLangs.forEach { add(Interpreter.speak(it)) }
    }

    private fun hasMic() = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun speakable(l: Locale) = (tts?.isLanguageAvailable(l) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE

    /**
     * Runs one throwaway request so the first real sentence doesn't pay the model's load time. On the emulator, the
     * first sentence took ~31 s cold vs ~4.6 s warm (speech-to-text 19.5 s → 3.1 s, translation 2.3 s → 64 ms).
     */
    private fun warmUp(what: String, block: suspend () -> Unit) = scope.launch {
        val t0 = System.currentTimeMillis()
        val err = try { block(); null } catch (e: Exception) { e.message }
        log("MESH warm_up what=$what ms=${System.currentTimeMillis() - t0} ok=${err == null}")
    }

    // ---------------- Translation models ----------------

    private suspend fun refreshTranslationReady() {
        translationReady = try {
            val langs = RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java).await()
                .map { it.language }.toSet()
            TranslateLanguage.HINDI in langs && TranslateLanguage.ENGLISH in langs
        } catch (e: Exception) {
            false
        }
        if (translationReady) {
            warmUp("translate_hi_en") { translate("नमस्ते", "hi", "en") }
            warmUp("translate_en_hi") { translate("hello", "en", "hi") }
        }
    }

    /** Downloads the Hindi and English translation models (~30 MB each, needs internet once). */
    fun downloadTranslation(onDone: (Boolean, String?) -> Unit) {
        if (translationDownloading) return
        translationDownloading = true
        scope.launch {
            val err = try {
                Translation.getClient(options("hi", "en")).use { it.downloadModelIfNeeded(DownloadConditions.Builder().build()).await() }
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            refreshTranslationReady()
            translationDownloading = false
            log("MESH translation_download ok=${err == null} error=${err ?: ""}")
            onDone(err == null, err)
        }
    }

    val translationAvailable get() = translationReady

    private fun options(from: String, to: String) = TranslatorOptions.Builder()
        .setSourceLanguage(if (from == "hi") TranslateLanguage.HINDI else TranslateLanguage.ENGLISH)
        .setTargetLanguage(if (to == "hi") TranslateLanguage.HINDI else TranslateLanguage.ENGLISH)
        .build()

    /** One client per direction, kept open: creating a translator reloads its model (slow for every sentence). */
    private val translators = mutableMapOf<String, com.google.mlkit.nl.translate.Translator>()

    suspend fun translate(text: String, from: String, to: String): String {
        val t = synchronized(translators) { translators.getOrPut("$from-$to") { Translation.getClient(options(from, to)) } }
        return t.translate(text).await()
    }

    // ---------------- Speech-to-text ----------------

    suspend fun recognize(pcm: ByteArray, lang: String): String = withContext(Dispatchers.Default) {
        val model = synchronized(models) { models[lang] } ?: error("no $lang speech model on this phone")
        Recognizer(model, Interpreter.SAMPLE_RATE.toFloat()).use { r ->
            r.acceptWaveForm(pcm, pcm.size)
            JSONObject(r.finalResult).optString("text")
        }
    }

    /** Languages whose speech model is loaded on this phone (long-recording transcription advertises these). */
    fun sttLanguages(): List<String> = synchronized(models) { models.keys.toList() }

    /**
     * Long-recording transcription: a piece of tens of seconds may hold several sentences. Vosk hands back each finished
     * sentence while the audio is fed in, so the audio goes in small steps and every finished sentence is kept (feeding
     * it all at once would keep only the last one).
     */
    suspend fun transcribe(pcm: ByteArray, lang: String): String = withContext(Dispatchers.Default) {
        val model = synchronized(models) { models[lang] } ?: error("no $lang speech model on this phone")
        val parts = mutableListOf<String>()
        Recognizer(model, Interpreter.SAMPLE_RATE.toFloat()).use { r ->
            val step = Interpreter.SAMPLE_RATE * 2 / 5 // 0.2 s of 16-bit samples
            var at = 0
            while (at < pcm.size) {
                ensureActive()
                val n = minOf(step, pcm.size - at)
                val chunk = if (at == 0 && n == pcm.size) pcm else pcm.copyOfRange(at, at + n)
                if (r.acceptWaveForm(chunk, n)) JSONObject(r.result).optString("text").takeIf { it.isNotBlank() }?.let(parts::add)
                at += n
            }
            JSONObject(r.finalResult).optString("text").takeIf { it.isNotBlank() }?.let(parts::add)
        }
        parts.joinToString(" ")
    }

    // ---------------- Microphone ----------------

    /**
     * Records one sentence: waits for speech (noise floor × 2.5), keeps ~300 ms before it so the first syllable isn't
     * clipped, and stops after [Interpreter.ListenRequest.silenceMs] of quiet or at maxMs. Returns empty PCM if nobody
     * spoke. A test phrase is synthesized with text-to-speech instead (marked synthetic).
     */
    @SuppressLint("MissingPermission") // checked in hasMic(); the coordinator only sends LISTEN to phones advertising it
    suspend fun record(req: Interpreter.ListenRequest): ByteArray {
        req.testPhrase?.let { return synthesize(it, req.from) }
        return withContext(Dispatchers.IO) {
            val rate = Interpreter.SAMPLE_RATE
            val frame = rate / 50 // 20 ms
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, frame * 2 * 4))
            val out = java.io.ByteArrayOutputStream()
            val preRoll = ArrayDeque<ShortArray>()
            try {
                rec.startRecording()
                val buf = ShortArray(frame)
                var noise = 0.0
                var frames = 0
                var speechFrames = 0
                var started = false
                var quietMs = 0L
                val maxFrames = req.maxMs / 20
                while (frames < maxFrames) {
                    ensureActive()
                    val n = rec.read(buf, 0, frame)
                    if (n <= 0) continue
                    frames++
                    val rms = rms(buf, n)
                    if (frames <= 10) { noise += rms / 10; continue } // first 200 ms: learn the room's noise level
                    val loud = rms > maxOf(noise * 2.5, 300.0)
                    val copy = buf.copyOf(n)
                    if (!started) {
                        preRoll.addLast(copy)
                        if (preRoll.size > 15) preRoll.removeFirst()
                        speechFrames = if (loud) speechFrames + 1 else 0
                        if (speechFrames >= 3) { started = true; preRoll.forEach { out.write(toBytes(it)) } }
                    } else {
                        out.write(toBytes(copy))
                        quietMs = if (loud) 0 else quietMs + 20
                        if (quietMs >= req.silenceMs) break
                    }
                }
            } finally {
                rec.stop()
                rec.release()
            }
            out.toByteArray()
        }
    }

    private fun rms(b: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) sum += b[i].toDouble() * b[i]
        return sqrt(sum / n)
    }

    private fun toBytes(s: ShortArray): ByteArray =
        ByteBuffer.allocate(s.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> s.forEach { b.putShort(it) } }.array()

    // ---------------- Text-to-speech ----------------

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String) {}
        override fun onDone(id: String) { synchronized(pending) { pending.remove(id) }?.complete(Unit) }
        @Deprecated("Deprecated in Java")
        override fun onError(id: String) { synchronized(pending) { pending.remove(id) }?.completeExceptionally(IllegalStateException("tts error")) }
        override fun onError(id: String, code: Int) { synchronized(pending) { pending.remove(id) }?.completeExceptionally(IllegalStateException("tts error $code")) }
    }

    private fun locale(lang: String) = if (lang == "hi") HINDI else Locale.US

    /** Speaks [text] out loud and returns when it has finished. */
    suspend fun speak(text: String, lang: String) = ttsLock.withLock {
        val engine = tts?.takeIf { ttsReady } ?: error("text-to-speech not ready")
        engine.language = locale(lang)
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>().also { synchronized(pending) { pending[id] = it } }
        // A rejected request never calls back, so fail now instead of waiting out the timeout.
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            synchronized(pending) { pending.remove(id) }
            error("text-to-speech rejected the request")
        }
        withTimeout(30_000) { done.await() }
    }

    /** Self-test input: text-to-speech rendered to a WAV file, then converted to 16 kHz mono PCM for Vosk. */
    private suspend fun synthesize(text: String, lang: String): ByteArray = ttsLock.withLock {
        val engine = tts?.takeIf { ttsReady } ?: error("text-to-speech not ready")
        engine.language = locale(lang)
        val file = File(ctx.cacheDir, "selftest.wav")
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>().also { synchronized(pending) { pending[id] = it } }
        if (engine.synthesizeToFile(text, null, file, id) != TextToSpeech.SUCCESS) {
            synchronized(pending) { pending.remove(id) }
            error("text-to-speech rejected the request")
        }
        withTimeout(30_000) { done.await() }
        val pcm = wavTo16kMono(file.readBytes())
        file.delete()
        pcm
    }

    companion object {
        val HINDI: Locale = Locale.forLanguageTag("hi-IN")

        /** Minimal WAV reader (PCM16) + linear resampling to 16 kHz mono. Enough for TTS output. */
        fun wavTo16kMono(wav: ByteArray): ByteArray {
            val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            var channels = 1
            var rate = Interpreter.SAMPLE_RATE
            var pos = 12
            var data: ShortArray? = null
            while (pos + 8 <= wav.size) {
                val id = String(wav, pos, 4)
                val len = b.getInt(pos + 4)
                if (id == "fmt ") { channels = b.getShort(pos + 10).toInt(); rate = b.getInt(pos + 12) }
                if (id == "data") {
                    val n = minOf(len, wav.size - pos - 8) / 2
                    data = ShortArray(n) { b.getShort(pos + 8 + it * 2) }
                    break
                }
                pos += 8 + len + (len and 1)
            }
            val src = data ?: return ByteArray(0)
            val mono = if (channels == 1) src else ShortArray(src.size / channels) { src[it * channels] }
            val outLen = (mono.size.toLong() * Interpreter.SAMPLE_RATE / rate).toInt()
            val out = ByteBuffer.allocate(outLen * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until outLen) {
                val x = i.toDouble() * rate / Interpreter.SAMPLE_RATE
                val i0 = x.toInt().coerceAtMost(mono.size - 1)
                val i1 = (i0 + 1).coerceAtMost(mono.size - 1)
                val v = mono[i0] + (mono[i1] - mono[i0]) * (x - i0)
                out.putShort(v.toInt().toShort())
            }
            return out.array()
        }
    }
}
