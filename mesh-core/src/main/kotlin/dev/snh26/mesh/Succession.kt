package dev.snh26.mesh

/**
 * Feature #3: who takes over if the coordinator disappears. The coordinator computes this order and sends it to every
 * phone in the Roster, so all phones follow the same list (nobody votes, so nobody can disagree).
 *
 * Best first: phones with enough power (charging, or battery at least [MIN_BATTERY]%), then more CPU cores, then more
 * RAM, then name (so equal phones still get a fixed order). Coordinating is light work; what matters most is that the
 * new coordinator doesn't die soon after, then that it can still compute fast.
 */
object Succession {
    const val MIN_BATTERY = 30

    data class Candidate(val name: String, val cores: Int, val ramMb: Long, val batteryPct: Int, val charging: Boolean)

    fun order(candidates: List<Candidate>): List<String> = candidates.sortedWith(
        compareByDescending<Candidate> { it.charging || it.batteryPct >= MIN_BATTERY }
            .thenByDescending { it.cores }
            .thenByDescending { it.ramMb }
            .thenBy { it.name },
    ).map { it.name }

    /**
     * How long phone [me] waits before taking over from [lost]: the first phone in line at once, the next after one
     * [stepMs] (if the first never showed up), and so on. Null = not in line (it just looks for the new coordinator).
     */
    fun takeoverDelayMs(successors: List<String>, lost: String, me: String, stepMs: Long): Long? {
        val line = successors.filter { it != lost }
        val i = line.indexOf(me)
        return if (i < 0) null else i * stepMs
    }
}
