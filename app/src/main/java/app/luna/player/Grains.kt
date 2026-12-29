package app.luna.player

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

private const val LATTICE = 64
private val lattice = Random(7).let { random -> FloatArray(LATTICE * LATTICE) { random.nextFloat() } }

private fun ease(t: Float) = t * t * (3 - 2 * t)

/** Smooth random hills from 0 to 1, always the same ones, so nothing flickers from frame to frame. */
private fun hills(x: Float, y: Float): Float {
    val (h, v) = ease(x % 1) to ease(y % 1)
    fun spot(right: Int, down: Int) = lattice[(y.toInt() + down) % LATTICE * LATTICE + (x.toInt() + right) % LATTICE]
    return (spot(0, 0) * (1 - h) + spot(1, 0) * h) * (1 - v) + (spot(0, 1) * (1 - h) + spot(1, 1) * h) * v
}

/** When the wave gets to a place, both from 0 to 1: loosely from left to right. */
private fun wave(x: Float, y: Float) = x * 0.72f + hills(x * 3.2f, y * 3.2f) * 0.28f

/** How far something is that takes [length] of the mix and has its turn at [turn]. */
private fun turn(progress: Float, turn: Float, length: Float) = ((progress - turn * (1 - length)) / length).coerceIn(0f, 1f)

/** How much of the old cover is gone at a place. */
internal fun gone(progress: Float, x: Float, y: Float) = ease(turn(progress, wave(x, y) * 0.7f + 0.15f, 0.3f))

/**
 * The loose grains between two covers. The old cover's lift off and drift away, the new cover's drift in and settle.
 * All of a frame's grains go to the graphics chip in one call, as one triangle each with a dot on it.
 */
internal class Grains(width: Float, height: Float, size: Float, from: (Float, Float) -> Int, to: (Float, Float) -> Int) {
    // Bigger on big screens, so there are never more than about 40,000.
    private val cell = maxOf(size, sqrt(width * height / 20_000))
    private val columns = ceil(width / cell).toInt()
    private val each = columns * ceil(height / cell).toInt()

    private val x = FloatArray(each * 2)
    private val y = FloatArray(each * 2)
    private val driftX = FloatArray(each * 2)
    private val driftY = FloatArray(each * 2)
    private val radius = FloatArray(each * 2)
    private val turn = FloatArray(each * 2)
    private val colour = IntArray(each * 2)

    private val corners = FloatArray(each * 2 * 6)
    private val dots = FloatArray(corners.size).also { for (i in it.indices) it[i] = DOT / 2f + SNUG[i % 6] * (DOT / 2f - 1) } // the dot leaves a pixel free on each side
    private val colours = IntArray(corners.size) // Android wants as many as there are numbers in corners

    var count = 0
        private set

    init {
        val random = Random(3)
        for (i in x.indices) {
            val old = i < each
            x[i] = (i % each % columns + 0.5f + (random.nextFloat() - 0.5f) * 0.6f) * cell
            y[i] = (i % each / columns + 0.5f + (random.nextFloat() - 0.5f) * 0.6f) * cell
            val (u, v) = (x[i] / width).coerceIn(0f, 1f) to (y[i] / height).coerceIn(0f, 1f)
            val far = cell * if (old) 3.6f else -3.6f
            driftX[i] = (1 + 1.1f * (hills(u * 12, v * 12) - 0.5f)) * far
            driftY[i] = (-0.35f + 1.1f * (hills(u * 12 + 20, v * 12 + 20) - 0.5f)) * far
            radius[i] = cell * (0.56f + 0.22f * random.nextFloat())
            turn[i] = wave(u, v) * 0.7f + random.nextFloat() * 0.3f
            val light = 0.85f + 0.3f * random.nextFloat()
            val c = (if (old) from else to)(u, v)
            fun lit(shift: Int) = ((c shr shift and 255) * light).toInt().coerceAtMost(255) shl shift
            colour[i] = lit(16) or lit(8) or lit(0)
        }
    }

    /** Works out where every grain is. Makes no garbage, because it runs for every frame. */
    fun place(progress: Float) {
        count = 0
        for (i in x.indices) {
            val t = turn(progress, turn[i], 0.34f)
            if (t <= 0f || t >= 1f) continue
            val away = ease(if (i < each) t else 1 - t)
            val r = radius[i] * sin(PI.toFloat() * t)
            val middleX = x[i] + driftX[i] * away
            val middleY = y[i] + driftY[i] * away
            for (corner in 0..2) {
                corners[count * 6 + corner * 2] = middleX + SNUG[corner * 2] * r
                corners[count * 6 + corner * 2 + 1] = middleY + SNUG[corner * 2 + 1] * r
            }
            val seen = (ease((t / 0.22f).coerceAtMost(1f)) * ease(((1 - t) / 0.22f).coerceAtMost(1f)) * 255).toInt()
            colours.fill(colour[i] or (seen shl 24), count * 3, count * 3 + 3)
            count++
        }
    }

    fun draw(canvas: Canvas) {
        if (count > 0) canvas.drawVertices(Canvas.VertexMode.TRIANGLES, count * 6, corners, 0, dots, 0, colours, 0, null, 0, 0, dot)
    }

    private companion object {
        const val DOT = 16

        /** The smallest triangle around a circle of radius 1. */
        val SNUG = floatArrayOf(0f, -2f, sqrt(3f), 1f, -sqrt(3f), 1f)

        val dot by lazy {
            val picture = Bitmap.createBitmap(DOT, DOT, Bitmap.Config.ARGB_8888)
            Canvas(picture).drawCircle(DOT / 2f, DOT / 2f, DOT / 2f - 1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            Paint(Paint.FILTER_BITMAP_FLAG).apply { shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        }
    }
}
