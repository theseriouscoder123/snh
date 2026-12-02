package dev.snh26.mesh.job

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer

/**
 * Feature #2: a live interpreter built as a 4-stage pipeline, each stage on a phone with that ability:
 *
 *   listen (mic phone) → speech-to-text → translate → speak (speaker phone)
 *
 * All offline. While one sentence is being translated or spoken, the mic phone is already recording the next one
 * (pipeline overlap). Android does the actual audio/ML work; this file holds everything that can be tested on the JVM:
 * stage layout, the data passed between stages, and executor wrappers that time each step.
 */
object Interpreter {
    enum class Direction(val from: String, val to: String) {
        HI_EN("hi", "en"),
        EN_HI("en", "hi"),
    }

    // Abilities a phone advertises. Language-specific, because a phone only has the models it downloaded/bundled.
    const val LISTEN = "listen"
    fun stt(lang: String) = "stt.$lang"
    fun translate(from: String, to: String) = "translate.$from-$to"
    fun speak(lang: String) = "speak.$lang"

    /**
     * Phone names to pin each stage to (null = any phone with the ability). The audio stages are usually pinned (the
     * phone the speaker holds, the phone facing the listener). The middle ones can be too: left alone, the scheduler
     * gives them to the fastest free phone, which is right for speed but hides the "every step on its own phone" split.
     */
    fun stages(
        dir: Direction,
        micPhone: String?,
        speakerPhone: String?,
        sttPhone: String? = null,
        translatePhone: String? = null,
    ) = listOf(
        Stage(LISTEN, pinTo = micPhone, idempotent = false), // records audio: never duplicated
        Stage(stt(dir.from), pinTo = sttPhone),
        Stage(translate(dir.from, dir.to), pinTo = translatePhone),
        Stage(speak(dir.to), pinTo = speakerPhone, idempotent = false), // plays audio: never duplicated
    )

    /**
     * What the coordinator asks the mic phone to do: record one sentence (stops after [silenceMs] of quiet).
     * [testPhrase]: SYNTHETIC input for self-tests. The mic phone speaks this text with its own text-to-speech into the
     * audio buffer instead of recording, so the whole pipeline can be checked without anyone talking. Marked [synthetic].
     */
    @Serializable
    data class ListenRequest(
        val from: String,
        val to: String,
        val maxMs: Long = 8_000,
        val silenceMs: Long = 900,
        val testPhrase: String? = null,
    )

    /** One sentence as it moves through the stages; each stage fills in its part (so the last stage carries it all). */
    @Serializable
    data class Utterance(
        val from: String,
        val to: String,
        val heard: String = "",
        val translated: String = "",
        val audioMs: Long = 0,
        val listenMs: Long = 0,
        val sttMs: Long = 0,
        val translateMs: Long = 0,
        val speakMs: Long = 0,
        val error: String? = null,
        /** True when the "audio" was a synthesized test phrase, not a person speaking. */
        val synthetic: Boolean = false,
    ) {
        /** Nothing was understood (silence or noise): later stages pass it through without speaking. */
        val isEmpty get() = heard.isBlank()
    }

    /** PCM format between listen and speech-to-text: 16-bit little-endian mono at 16 kHz (what Vosk expects). */
    const val SAMPLE_RATE = 16_000

    private val json = Json { ignoreUnknownKeys = true }

    fun encodeRequest(r: ListenRequest) = json.encodeToString(ListenRequest.serializer(), r).encodeToByteArray()
    fun decodeRequest(b: ByteArray) = json.decodeFromString(ListenRequest.serializer(), b.decodeToString())
    fun encode(u: Utterance) = json.encodeToString(Utterance.serializer(), u).encodeToByteArray()
    fun decode(b: ByteArray) = json.decodeFromString(Utterance.serializer(), b.decodeToString())

    /** Listen → STT carries audio too: [u32 header length][Utterance JSON][PCM]. Audio never goes further than STT. */
    fun encodeAudio(u: Utterance, pcm: ByteArray): ByteArray {
        val header = encode(u)
        return ByteBuffer.allocate(4 + header.size + pcm.size).putInt(header.size).put(header).put(pcm).array()
    }

    fun decodeAudio(b: ByteArray): Pair<Utterance, ByteArray> {
        val buf = ByteBuffer.wrap(b)
        val n = buf.int
        require(n in 0..buf.remaining()) { "bad audio frame" }
        val header = ByteArray(n).also { buf.get(it) }
        return decode(header) to ByteArray(buf.remaining()).also { buf.get(it) }
    }

    fun audioMs(pcm: ByteArray) = pcm.size / 2 * 1000L / SAMPLE_RATE

    // ---- Executor wrappers: the Android side passes in the real recorder / recogniser / translator / speaker ----

    fun listenExecutor(record: suspend (ListenRequest) -> ByteArray, clock: () -> Long) = TaskExecutor { input ->
        val req = decodeRequest(input)
        val t0 = clock()
        val pcm = try {
            record(req)
        } catch (e: Exception) {
            return@TaskExecutor encodeAudio(Utterance(req.from, req.to, error = "mic: ${e.message}"), ByteArray(0))
        }
        encodeAudio(
            Utterance(req.from, req.to, audioMs = audioMs(pcm), listenMs = clock() - t0, synthetic = req.testPhrase != null),
            pcm,
        )
    }

    fun sttExecutor(recognize: suspend (pcm: ByteArray, lang: String) -> String, clock: () -> Long) = TaskExecutor { input ->
        val (u, pcm) = decodeAudio(input)
        if (u.error != null || pcm.isEmpty()) return@TaskExecutor encode(u)
        val t0 = clock()
        val out = try {
            u.copy(heard = recognize(pcm, u.from).trim())
        } catch (e: Exception) {
            u.copy(error = "speech-to-text: ${e.message}")
        }
        encode(out.copy(sttMs = clock() - t0))
    }

    fun translateExecutor(translate: suspend (text: String, from: String, to: String) -> String, clock: () -> Long) =
        TaskExecutor { input ->
            val u = decode(input)
            if (u.error != null || u.isEmpty) return@TaskExecutor input
            val t0 = clock()
            val out = try {
                u.copy(translated = translate(u.heard, u.from, u.to).trim())
            } catch (e: Exception) {
                u.copy(error = "translate: ${e.message}")
            }
            encode(out.copy(translateMs = clock() - t0))
        }

    fun speakExecutor(speak: suspend (text: String, lang: String) -> Unit, clock: () -> Long) = TaskExecutor { input ->
        val u = decode(input)
        if (u.error != null || u.translated.isBlank()) return@TaskExecutor input
        val t0 = clock()
        val out = try {
            speak(u.translated, u.to)
            u
        } catch (e: Exception) {
            u.copy(error = "speak: ${e.message}")
        }
        encode(out.copy(speakMs = clock() - t0))
    }
}
