package dev.snh26.mesh.job

import kotlinx.serialization.Serializable

/**
 * One step of a pipeline job.
 *
 * Why pipelines: the plain jobs split DATA (every phone runs the same task on different slices). A pipeline splits
 * ABILITIES: each stage needs something different (a microphone, speech recognition, translation, a speaker), so
 * different phones contribute different things to one application. Items flow through the stages in order, and
 * different items can be in different stages at the same time on different phones (pipeline parallelism).
 *
 * @param kind the ability the stage needs (a TaskKinds value the phone must advertise).
 * @param pinTo optional phone name: the stage must run on that phone (e.g. the phone the speaker is holding).
 *   If that phone dies the stage falls back to any capable phone, so the pipeline keeps going.
 * @param idempotent false for stages with side effects (record audio, play audio): the coordinator never runs a
 *   backup copy of them, so nothing is recorded or spoken twice.
 */
@Serializable // travels in SubmitJob when a worker phone submits a job
data class Stage(val kind: String, val pinTo: String? = null, val idempotent: Boolean = true)
