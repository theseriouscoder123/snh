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
 * a single-phone render. Output per tile: one byte per pixel, 0 = inside the set, otherwise a colour band 1..255 that
 * grows with log(iterations) (see [band]); the app maps bands to a smooth gradient.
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

    /**
     * Escape iterations -> colour band. Log scale because iteration counts near the set's edge span 1..maxIter: a linear
     * or cyclic mapping makes neighbouring pixels jump between unrelated colours (the old "noisy" look). StrictMath
     * gives bit-identical results on every phone, so a tile looks the same whoever renders it.
     */
    fun bandTable(maxIter: Int): ByteArray {
        val top = StrictMath.log(maxIter + 1.0)
        return ByteArray(maxIter) { n -> (1 + (254 * StrictMath.log(n + 1.0) / top).toInt()).coerceIn(1, 255).toByte() }
    }

    fun render(t: FractalTile): ByteArray {
        val bands = bandTable(t.maxIter)
        val out = ByteArray(t.w * t.h)
        var i = 0
        for (py in t.y until t.y + t.h) {
            val ci = t.centerY + (py - t.height / 2.0) * t.scale
            for (px in t.x until t.x + t.w) {
                val cr = t.centerX + (px - t.width / 2.0) * t.scale
                val n = escape(cr, ci, t.maxIter)
                out[i++] = if (n < 0) 0 else bands[n]
            }
        }
        return out
    }

    /** Iterations until |z| > 2, or -1 if it never escapes (inside the set). */
    private fun escape(cr: Double, ci: Double, maxIter: Int): Int {
        var zr = 0.0
        var zi = 0.0
        var n = 0
        while (n < maxIter) {
            val zr2 = zr * zr
            val zi2 = zi * zi
            if (zr2 + zi2 > 4.0) return n
            zi = 2 * zr * zi + ci
            zr = zr2 - zi2 + cr
            n++
        }
        return -1
    }

    /**
     * The tile in the binary layout the WebAssembly fractal plugin reads (plugins/mandelbrot/plugin.wat): six i32s,
     * maxIter, padding, three f64s, then the colour band table (WebAssembly has no log(), so the host sends it).
     */
    fun pluginInput(t: FractalTile): ByteArray {
        val bands = bandTable(t.maxIter)
        return java.nio.ByteBuffer.allocate(56 + bands.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(t.x).putInt(t.y).putInt(t.w).putInt(t.h).putInt(t.width).putInt(t.height).putInt(t.maxIter).putInt(0)
            .putDouble(t.centerX).putDouble(t.centerY).putDouble(t.scale)
            .put(bands).array()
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
