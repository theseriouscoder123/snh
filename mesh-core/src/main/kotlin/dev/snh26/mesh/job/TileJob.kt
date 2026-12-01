package dev.snh26.mesh.job

import kotlinx.coroutines.delay
import java.security.MessageDigest

/** Runs one task. On a phone this is real CPU work; in tests it can add a simulated cost in virtual time. */
fun interface TaskExecutor {
    suspend fun execute(input: ByteArray): ByteArray
}

/** CPU-heavy, deterministic work: iterated SHA-256 over a tile. Same input gives the same output on every device. */
class HashTileExecutor(private val rounds: Int = 2_000) : TaskExecutor {
    override suspend fun execute(input: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        var d = md.digest(input)
        repeat(rounds - 1) { d = md.digest(d) }
        return d
    }
}

/** Test helper: adds [costMs] of virtual time so speed-up can be measured under kotlinx-coroutines-test. */
class SimulatedCostExecutor(private val costMs: Long, private val inner: TaskExecutor) : TaskExecutor {
    override suspend fun execute(input: ByteArray): ByteArray {
        delay(costMs)
        return inner.execute(input)
    }
}

/**
 * Simulator mode: runs the real executor, then waits so the task takes [factor] x as long, like a slower phone.
 * (A 4x-slower phone = factor 4.0.) Results are real; only the timing is simulated.
 */
class SlowedExecutor(private val factor: Double, private val clock: () -> Long, private val inner: TaskExecutor) : TaskExecutor {
    override suspend fun execute(input: ByteArray): ByteArray {
        val t0 = clock()
        val out = inner.execute(input)
        val extra = ((clock() - t0) * (factor - 1)).toLong()
        if (extra > 0) delay(extra)
        return out
    }
}

/** A clearly parallel job: split the input into tiles, process each independently, then combine in order. */
class TileJob(val id: String, input: ByteArray, tileCount: Int) {
    val tiles: List<ByteArray>

    init {
        require(tileCount > 0 && input.isNotEmpty())
        val size = (input.size + tileCount - 1) / tileCount
        tiles = (0 until tileCount).map { i ->
            input.copyOfRange(minOf(i * size, input.size), minOf((i + 1) * size, input.size))
        }
    }

    /** Order matters: results are combined by task index, so the answer can't depend on which phone finished first. */
    fun aggregate(results: List<ByteArray>): String {
        require(results.size == tiles.size)
        val md = MessageDigest.getInstance("SHA-256")
        results.forEach { md.update(it) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun toMeshJob() = MeshJob(id, TaskKinds.HASH, tiles)

    /** The single-device reference answer. */
    suspend fun runLocally(executor: TaskExecutor): String = aggregate(tiles.map { executor.execute(it) })
}
