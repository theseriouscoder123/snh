package dev.snh26.mesh.job

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One rectangle of the image, in pixels, plus the view it belongs to. Sent as the task input (small JSON). */
@Serializable
data class FractalTile(
    val index: Int,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val width: Int,
    val height: Int,
    val centerX: Double,
    val centerY: Double,
    /** Complex-plane units per pixel (smaller = deeper zoom). */
    val scale: Double,
    val maxIter: Int,
)

/**
 * Use case A: a Mandelbrot image split into tiles, each rendered on whichever phone the scheduler picks.
 * Pure Kotlin, deterministic (IEEE doubles), so a tile renders identically on every phone and the assembled image equals
 * a single-phone render. Output per tile: one byte per pixel, 0 = inside the set, otherwise 1 + (iterations mod 255);
 * the app maps bytes to colours.
 */
object Mandelbrot {
    private val json = Json

    /** Default view: "Seahorse Valley", detailed and expensive enough that splitting the work visibly pays off. */
    const val SEAHORSE_X = -0.743643887037151
    const val SEAHORSE_Y = 0.131825904205330

    fun tiles(
        width: Int,
        height: Int,
        tilesX: Int,
        tilesY: Int,
        centerX: Double = SEAHORSE_X,
        centerY: Double = SEAHORSE_Y,
        span: Double = 0.012,
        maxIter: Int = 2_000,
    ): List<FractalTile> {
        require(width > 0 && height > 0 && tilesX in 1..width && tilesY in 1..height && maxIter > 0)
        val scale = span / width
        // Integer splitting that covers every pixel exactly once even when sizes don't divide evenly.
        fun edges(total: Int, parts: Int) = (0..parts).map { it * total / parts }
        val xs = edges(width, tilesX)
        val ys = edges(height, tilesY)
        var index = 0
        return buildList {
            for (ty in 0 until tilesY) for (tx in 0 until tilesX) {
                add(FractalTile(index++, xs[tx], ys[ty], xs[tx + 1] - xs[tx], ys[ty + 1] - ys[ty], width, height, centerX, centerY, scale, maxIter))
            }
        }
    }

    fun job(id: String, tiles: List<FractalTile>) =
        MeshJob(id, TaskKinds.MANDELBROT, tiles.map { encode(it) })

    fun encode(t: FractalTile): ByteArray = json.encodeToString(FractalTile.serializer(), t).encodeToByteArray()
    fun decode(input: ByteArray): FractalTile = json.decodeFromString(FractalTile.serializer(), input.decodeToString())

    val executor = TaskExecutor { input -> render(decode(input)) }

    fun render(t: FractalTile): ByteArray {
        val out = ByteArray(t.w * t.h)
        var i = 0
        for (py in t.y until t.y + t.h) {
            val ci = t.centerY + (py - t.height / 2.0) * t.scale
            for (px in t.x until t.x + t.w) {
                val cr = t.centerX + (px - t.width / 2.0) * t.scale
                out[i++] = pixel(cr, ci, t.maxIter)
            }
        }
        return out
    }

    private fun pixel(cr: Double, ci: Double, maxIter: Int): Byte {
        var zr = 0.0
        var zi = 0.0
        var n = 0
        while (n < maxIter) {
            val zr2 = zr * zr
            val zi2 = zi * zi
            if (zr2 + zi2 > 4.0) return (1 + n % 255).toByte()
            zi = 2 * zr * zi + ci
            zr = zr2 - zi2 + cr
            n++
        }
        return 0 // inside the set
    }

    /** Places tile results into one width×height image (row-major, one byte per pixel). */
    fun assemble(tiles: List<FractalTile>, results: List<ByteArray>): ByteArray {
        require(tiles.isNotEmpty() && tiles.size == results.size)
        val width = tiles[0].width
        val image = ByteArray(width * tiles[0].height)
        tiles.zip(results).forEach { (t, px) ->
            require(px.size == t.w * t.h) { "tile ${t.index} has ${px.size} bytes, expected ${t.w * t.h}" }
            for (row in 0 until t.h) px.copyInto(image, (t.y + row) * width + t.x, row * t.w, (row + 1) * t.w)
        }
        return image
    }
}
