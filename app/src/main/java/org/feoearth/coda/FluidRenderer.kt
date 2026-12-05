package org.feoearth.coda

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal interface FluidRenderer {
    fun draw(canvas: Canvas, width: Float, height: Float, current: FluidTexture, previous: FluidTexture?,
        blend: Float, motion: FluidMotion, dark: Float, contrast: Boolean)
}

@RequiresApi(33)
internal class AgslFluidRenderer(context: Context) : FluidRenderer {
    private val shader = RuntimeShader(context.resources.openRawResource(R.raw.artwork_flow).bufferedReader().use { it.readText() })
    private val paint = Paint().apply { shader = this@AgslFluidRenderer.shader }
    private var lastCurrent: FluidTexture? = null
    private var lastPrevious: FluidTexture? = null

    override fun draw(canvas: Canvas, width: Float, height: Float, current: FluidTexture, previous: FluidTexture?,
        blend: Float, motion: FluidMotion, dark: Float, contrast: Boolean) {
        val prior = previous ?: current
        if (lastCurrent !== current) {
            shader.setInputShader("currentCover", bitmapShader(current.raw))
            shader.setFloatUniform("currentSize", current.width.toFloat(), current.height.toFloat())
            lastCurrent = current
        }
        if (lastPrevious !== prior) {
            shader.setInputShader("previousCover", bitmapShader(prior.raw))
            shader.setFloatUniform("previousSize", prior.width.toFloat(), prior.height.toFloat())
            lastPrevious = prior
        }
        val bands = motion.bands
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("time", motion.time.toFloat())
        shader.setFloatUniform("darkness", dark)
        shader.setFloatUniform("blend", blend)
        shader.setFloatUniform("contrast", if (contrast) 1f else 0f)
        shader.setFloatUniform("energy", motion.energy)
        shader.setFloatUniform("pulse", motion.pulse)
        shader.setFloatUniform("bandsLow", bands[0], bands[1], bands[2], bands[3])
        shader.setFloatUniform("bandsHigh", bands[4], bands[5], 0f, 0f)
        shader.setFloatUniform("melody", motion.melody)
        shader.setFloatUniform("melodyPulse", motion.melodyPulse)
        shader.setFloatUniform("detail", motion.detail)
        canvas.drawRect(0f, 0f, width, height, paint)
    }

    private fun bitmapShader(bitmap: Bitmap) = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        .apply { setFilterMode(BitmapShader.FILTER_MODE_LINEAR) }
}

/** Canvas approximates the same inverse warp on a reusable grid without a full-screen layer. */
internal class CanvasFluidRenderer(private val mesh: Int, private val lite: Boolean = false) : FluidRenderer {
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val edgeShade = Paint()
    private val vertices = FloatArray((mesh + 1) * (mesh + 1) * 2)
    private val lens = CanvasWarp(mesh)
    private val color = ColorMatrix()
    private var lastDarkStep = -1
    private var lastContrast = false
    private var lastWidth = 0f
    private var lastHeight = 0f

    override fun draw(canvas: Canvas, width: Float, height: Float, current: FluidTexture, previous: FluidTexture?,
        blend: Float, motion: FluidMotion, dark: Float, contrast: Boolean) {
        val darknessStep = (dark * 16f).roundToInt()
        if (lastDarkStep != darknessStep || lastContrast != contrast || lastWidth != width || lastHeight != height) {
            lastDarkStep = darknessStep
            lastContrast = contrast
            lastWidth = width
            lastHeight = height
            updateColor(width, height, darknessStep / 16f, contrast)
        }
        lens.update(width, height, motion)
        if (previous != null && blend < .999f) drawCover(canvas, previous, width, height, motion, 1f)
        drawCover(canvas, current, width, height, motion, if (previous == null) 1f else blend)
        canvas.drawRect(0f, 0f, width, height, shade)
        if (darknessStep > 0 && !lite) canvas.drawRect(0f, 0f, width, height, edgeShade)
    }

    private fun drawCover(canvas: Canvas, cover: FluidTexture, width: Float, height: Float, motion: FluidMotion, opacity: Float) {
        if (opacity <= .001f) return
        val t = motion.time.toFloat()
        val side = maxOf(width, height)
        val short = minOf(width, height)
        val zoom = 1f + motion.energy * .02f + motion.lowSwell * .053f + motion.pulse * .06f + motion.melodyPulse * .03f
        // Extend the base so inverse mesh approximation cannot expose the corners.
        val diagonal = hypot(width, height) * zoom * 1.08f
        drawLayer(canvas, cover.canvas, width, height, width / 2, height / 2,
            diagonal, diagonal, t * .065f, opacity, motif = false)
        val spread = .12f + motion.melody * .045f
        val wide = side * zoom
        for (i in 1..2) {
            if (lite && i == 2) break
            val dx = (if (i == 1) -.36f else .32f) + sin(t * .09f + i) * spread
            val dy = (if (i == 1) -.27f else .30f) + cos(t * .07f + i) * spread
            val angle = if (i == 1) -t * .085f + 1.7f else t * .055f + 3.8f
            drawLayer(canvas, cover.feathered, width, height, width / 2 + dx * wide,
                height / 2 + dy * wide, wide, wide, angle, .78f * opacity, motif = false)
        }
        val aspect = maxOf(cover.width, cover.height).toFloat()
        val breath = short * 1.42f * (1f + motion.energy * .013f + motion.lowSwell * .06f + motion.pulse * .027f)
        val cx = width * (.5f + .15f * fluidSmooth(1f, 1.6f, width / height)) + sin(t * .27f) * .085f * short
        val cy = height * .48f + sin(t * .21f) * .055f * short
        drawLayer(canvas, cover.motif, width, height, cx, cy, breath * cover.width / aspect, breath * cover.height / aspect,
            sin(t * .19f) * .11f, .54f * opacity, motif = true)
    }

    private fun drawLayer(canvas: Canvas, bitmap: Bitmap, width: Float, height: Float, cx: Float, cy: Float,
        layerWidth: Float, layerHeight: Float, angle: Float, opacity: Float, motif: Boolean) {
        val c = cos(angle)
        val s = sin(angle)
        var out = 0
        for (row in 0..mesh) {
            val y = (row.toFloat() / mesh - .5f) * layerHeight
            for (col in 0..mesh) {
                val x = (col.toFloat() / mesh - .5f) * layerWidth
                val sx = (cx + c * x - s * y) / width
                val sy = (cy + s * x + c * y) / height
                lens.inverse(sx, sy, motif, vertices, out)
                vertices[out++] *= width
                vertices[out++] *= height
            }
        }
        imagePaint.alpha = (255f * opacity).roundToInt()
        canvas.drawBitmapMesh(bitmap, mesh, mesh, vertices, 0, null, 0, imagePaint)
    }

    private fun updateColor(width: Float, height: Float, dark: Float, contrast: Boolean) {
        val factor = (.8f - .12f * dark - if (contrast) .10f else 0f) * if (contrast) .90f else 1f
        // Saturation and ceiling are folded into the per-texture filter on Canvas.
        color.setSaturation(1.65f)
        val values = color.array
        for (i in values.indices) values[i] *= if (i < 15) factor else 1f
        imagePaint.colorFilter = ColorMatrixColorFilter(color)
        val bottom = ((.05f + dark * .09f) * 255f).roundToInt() shl 24
        shade.shader = LinearGradient(0f, 0f, 0f, height, intArrayOf(0, 0, bottom),
            floatArrayOf(0f, .55f - dark * .4f, 1f), Shader.TileMode.CLAMP)
        val edge = (dark * .10f * 255f).roundToInt() shl 24
        edgeShade.shader = RadialGradient(width / 2, height / 2, hypot(width, height) / 2,
            intArrayOf(0, 0, edge), floatArrayOf(0f, .40f, 1f), Shader.TileMode.CLAMP)
    }
}

/** Stores displacement in screen coordinates so every texture layer reuses it. */
private class CanvasWarp(private val grid: Int) {
    private val stride = grid + 1
    private val warped = FloatArray(stride * stride * 2)
    private val bent = FloatArray(warped.size)
    private val cx = FloatArray(6)
    private val cy = FloatArray(6)
    private val c = FloatArray(6)
    private val s = FloatArray(6)
    private val radius = FloatArray(6)

    fun update(width: Float, height: Float, motion: FluidMotion) {
        val t = motion.time.toFloat()
        val short = minOf(width, height)
        val ax = width / short
        val ay = height / short
        for (i in 0 until 6) {
            val phase = i * 1.7f
            val strength = motion.bands[i]
            val outward = hypot(HomeX[i] - .5f, HomeY[i] - .5f)
            cx[i] = HomeX[i] + sin(t * .07f + phase) * .07f + (HomeX[i] - .5f) / outward * strength * .12f
            cy[i] = HomeY[i] + cos(t * .06f + phase * 1.3f) * .07f + (HomeY[i] - .5f) / outward * strength * .12f
            val angle = t * .05f + i * 1.1f
            c[i] = cos(angle)
            s[i] = sin(angle)
            val value = Radius[i] * (.9f + strength * .15f)
            radius[i] = value * value
        }
        val fold = .065f + motion.energy * .02f + motion.lowSwell * .08f + motion.pulse * .06f +
            motion.melody * .04f + motion.melodyPulse * .028f
        val rotation = sin(t * .10f) * .13f + motion.pulse * .04f
        val ws = sin(rotation)
        val wc = cos(rotation)
        var at = 0
        for (row in 0..grid) for (col in 0..grid) {
            val x = col.toFloat() / grid
            val y = row.toFloat() / grid
            var shiftX = 0f
            var shiftY = 0f
            var pull = 0f
            for (i in 0 until 6) {
                val strength = motion.bands[i]
                if (strength < .001f) continue
                val dx = (x - cx[i]) * ax
                val dy = (y - cy[i]) * ay
                val qx = (c[i] * dx + s[i] * dy) / (1f + strength * .60f)
                val qy = (c[i] * dy - s[i] * dx) * (1f + strength * .20f)
                val falloff = exp(-(qx * qx + qy * qy) / radius[i]) * strength
                val twist = Twist[i] * falloff
                val ts = sin(twist)
                val tc = cos(twist)
                val weight = falloff * Lens[i]
                shiftX += ((tc * dx + ts * dy) * (1f - weight) - dx) / ax
                shiftY += ((tc * dy - ts * dx) * (1f - weight) - dy) / ay
                pull += weight
            }
            val cap = minOf(1f, .44f / maxOf(pull, .001f))
            bent[at] = shiftX * cap
            bent[at + 1] = shiftY * cap
            val px = x + bent[at] - .5f
            val py = y + bent[at + 1] - .5f
            val u = px + sin(py * 7f + t * .31f) * motion.detail * .008f + sin(py * 4.8f + t * .13f) * fold
            val v = py + cos(px * 6f - t * .27f) * motion.detail * .008f + cos(px * 4.1f - t * .11f) * fold
            warped[at++] = (wc * u + ws * v) * .84f + .5f - x
            warped[at++] = (wc * v - ws * u) * .84f + .5f - y
        }
    }

    fun inverse(x: Float, y: Float, motif: Boolean, output: FloatArray, at: Int) {
        val field = if (motif) bent else warped
        var guessX = x
        var guessY = y
        repeat(2) {
            val gx = (guessX * grid).coerceIn(0f, grid.toFloat())
            val gy = (guessY * grid).coerceIn(0f, grid.toFloat())
            val col = gx.toInt().coerceAtMost(grid - 1)
            val row = gy.toInt().coerceAtMost(grid - 1)
            val i = (row * stride + col) * 2
            val wx = gx - col
            val wy = gy - row
            val j = i + stride * 2
            guessX = x - interpolate(field, i, j, wx, wy)
            guessY = y - interpolate(field, i + 1, j + 1, wx, wy)
        }
        output[at] = guessX
        output[at + 1] = guessY
    }

    private fun interpolate(values: FloatArray, i: Int, j: Int, x: Float, y: Float): Float {
        val a = values[i] + (values[i + 2] - values[i]) * x
        val b = values[j] + (values[j + 2] - values[j]) * x
        return a + (b - a) * y
    }

    private companion object {
        val HomeX = floatArrayOf(.24f, .78f, .30f, .72f, .46f, .82f)
        val HomeY = floatArrayOf(.82f, .76f, .48f, .42f, .20f, .14f)
        val Radius = floatArrayOf(.60f, .54f, .46f, .42f, .37f, .32f)
        val Lens = floatArrayOf(.413f, .387f, .333f, .32f, .307f, .307f)
        val Twist = floatArrayOf(.336f, -.304f, .288f, -.288f, .304f, -.32f)
    }
}
