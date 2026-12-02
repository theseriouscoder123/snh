package dev.snh26.mesh

import dev.snh26.mesh.job.Interpreter

/**
 * Runs the interpreter pipeline continuously: as soon as the mic phone finishes recording one sentence, it is asked to
 * record the next, while the previous sentence moves on through speech-to-text, translation and speech on other phones.
 * Must be used on the coordinator's (single-threaded) mesh scope.
 *
 * [onProgress] is called for every finished stage of every sentence: (sentence number, stage index, utterance so far, phone).
 */
class LiveInterpreter(
    private val coordinator: Coordinator,
    private val direction: Interpreter.Direction,
    micPhone: String?,
    speakerPhone: String?,
    sttPhone: String? = null,
    translatePhone: String? = null,
    private val onProgress: (sentence: Int, stage: Int, u: Interpreter.Utterance, phone: String) -> Unit,
) {
    private val stages = Interpreter.stages(direction, micPhone, speakerPhone, sttPhone, translatePhone)
    private var stream: Coordinator.PipelineStream? = null
    private var running = false

    val isRunning get() = running

    suspend fun start(id: String) {
        check(stream == null) { "already started" }
        running = true
        val s = coordinator.openPipeline(id, stages, onStage = { d ->
            val u = if (d.stage == 0) Interpreter.decodeAudio(d.output).first else Interpreter.decode(d.output)
            onProgress(d.item, d.stage, u, d.phone)
            // The sentence has been recorded: start recording the next one right away.
            if (d.stage == 0 && running) listen()
        }) { _, _ -> }
        stream = s
        listen()
    }

    private suspend fun listen() {
        stream?.push(Interpreter.encodeRequest(Interpreter.ListenRequest(direction.from, direction.to)))
    }

    /** Stop listening, let sentences already recorded finish (translated and spoken), then end the job. */
    suspend fun stop() {
        running = false
        stream?.close()
        stream = null
    }

    /** Stop now, dropping anything in flight. */
    suspend fun abort() {
        running = false
        stream?.abort()
        stream = null
    }
}
