package dev.snh26.mesh

import kotlinx.serialization.Serializable

/**
 * Feature #8: why the scheduler sent a task to the phone it chose, in words a person can check. Built at the moment of
 * the decision from the same numbers the scheduler used, so it explains the real decision, not a guess made afterwards.
 *
 * [reason]: the rule that decided it (earliest estimated finish, pinned stage, survey, backup copy, retry...).
 * [options]: every phone that was online then, with its estimated finish time or why it couldn't take the task.
 */
@Serializable
data class Why(val reason: String, val options: List<Option>) {
    @Serializable
    data class Option(
        val phone: String,
        /** Estimated finish time for this task on that phone, in ms (null = it couldn't take the task). */
        val estMs: Long?,
        val note: String,
        val chosen: Boolean = false,
    )

    companion object {
        /** "~1.2 s" / "~340 ms" */
        fun ms(v: Double): String = if (v >= 1_000) "~%.1f s".format(v / 1_000) else "~${v.toLong()} ms"
    }
}
