package dev.snh26.mesh

import dev.snh26.mesh.job.TaskExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

/**
 * Feature #9: what the owner of a phone allows the mesh to do with it. Checked on the phone itself; the coordinator only
 * sees the result (Capabilities.paused) and never sends work to a paused phone.
 */
@Serializable
data class TrustPolicy(
    /** The owner switched sharing off. */
    val pausedByUser: Boolean = false,
    /** Stop taking work below this battery level (unless charging). */
    val batteryFloorPct: Int = 15,
    val chargingOnly: Boolean = false,
    /** Share of the time the phone may spend computing for the mesh (100 = no limit). */
    val cpuCapPct: Int = 100,
) {
    /** Why this phone shouldn't take work right now, or null. [thermal]: Android's thermal status (0 none … 6 shutdown). */
    fun pauseReason(batteryPct: Int, charging: Boolean, thermal: Int = 0): String? = when {
        pausedByUser -> "paused by its owner"
        chargingOnly && !charging -> "only shares while charging"
        !charging && batteryPct < batteryFloorPct -> "battery $batteryPct% is below its $batteryFloorPct% floor"
        thermal >= THERMAL_SEVERE -> "too hot, cooling down"
        else -> null
    }

    /** CPU cap in force: halved (at most 50 %) while the phone is warm, so it cools before it has to stop. */
    fun effectiveCapPct(thermal: Int = 0): Int =
        (if (thermal >= THERMAL_MODERATE) minOf(cpuCapPct, 50) else cpuCapPct).coerceIn(10, 100)

    companion object {
        /** Android PowerManager.THERMAL_STATUS_MODERATE / _SEVERE. */
        const val THERMAL_MODERATE = 2
        const val THERMAL_SEVERE = 3
    }
}

/**
 * Feature #9: CPU cap as a duty cycle. After a task that computed for T ms, the phone rests T × (100 − cap) / cap ms
 * before its next task (50 % cap: rest as long as it worked). The rest counts in the time the phone reports, so the
 * scheduler sees a capped phone as slower and gives it proportionally less work: no special case needed.
 */
class DutyCycleExecutor(private val capPct: () -> Int, private val clock: () -> Long, private val inner: TaskExecutor) : TaskExecutor {
    override suspend fun execute(input: ByteArray): ByteArray {
        val t0 = clock()
        val out = inner.execute(input)
        val cap = capPct().coerceIn(10, 100)
        if (cap < 100) delay((clock() - t0) * (100 - cap) / cap)
        return out
    }
}

/**
 * Feature #9: "What ran on my phone". Every task this phone executes for the mesh (as worker, or as the coordinator's own
 * compute) is logged here with its kind, duration and outcome; [running] says which kinds are executing right now (e.g.
 * to show "the mesh is using your microphone"). Wrap the executor map with [watch].
 */
class ActivityLog(private val clock: () -> Long, private val max: Int = 200) {
    data class Entry(val at: Long, val kind: String, val ms: Long, val ok: Boolean, val error: String? = null)

    private val entries = ArrayDeque<Entry>()
    private val runningKinds = mutableMapOf<String, Int>()

    @Synchronized
    fun entries(): List<Entry> = entries.toList()

    @Synchronized
    fun running(): Set<String> = runningKinds.filterValues { it > 0 }.keys

    /** [base] with every execution logged. Live view: follows changes to [base] (e.g. plugins installed later). */
    fun watch(base: Map<String, TaskExecutor>): Map<String, TaskExecutor> = object : AbstractMap<String, TaskExecutor>() {
        override val entries: Set<Map.Entry<String, TaskExecutor>> get() = base.mapValues { (k, e) -> wrap(k, e) }.entries
        override fun get(key: String): TaskExecutor? = base[key]?.let { wrap(key, it) }
        override fun containsKey(key: String) = base.containsKey(key)
    }

    private fun wrap(kind: String, e: TaskExecutor) = TaskExecutor { input ->
        val t0 = clock()
        change(kind, +1)
        try {
            e.execute(input).also { add(Entry(t0, kind, clock() - t0, ok = true)) }
        } catch (c: CancellationException) {
            add(Entry(t0, kind, clock() - t0, ok = false, error = "cancelled"))
            throw c
        } catch (x: Exception) {
            add(Entry(t0, kind, clock() - t0, ok = false, error = x.message ?: x.javaClass.simpleName))
            throw x
        } finally {
            change(kind, -1)
        }
    }

    @Synchronized
    private fun change(kind: String, d: Int) {
        runningKinds[kind] = (runningKinds[kind] ?: 0) + d
    }

    @Synchronized
    private fun add(e: Entry) {
        entries.addLast(e)
        while (entries.size > max) entries.removeFirst()
    }
}

/** Feature #9: [base] with the CPU cap applied to every executor, live (follows plugins installed later). */
fun dutyCycled(base: Map<String, TaskExecutor>, capPct: () -> Int, clock: () -> Long): Map<String, TaskExecutor> =
    object : AbstractMap<String, TaskExecutor>() {
        override val entries: Set<Map.Entry<String, TaskExecutor>>
            get() = base.mapValues { (_, e) -> DutyCycleExecutor(capPct, clock, e) }.entries
        override fun get(key: String): TaskExecutor? = base[key]?.let { DutyCycleExecutor(capPct, clock, it) }
        override fun containsKey(key: String) = base.containsKey(key)
    }
