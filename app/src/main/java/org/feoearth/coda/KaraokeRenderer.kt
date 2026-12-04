// SPDX-License-Identifier: AGPL-3.0-or-later
// Android adaptation of Coda's KaraokeGlyphRenderer and KaraokeGlyphVisualState.
package org.feoearth.coda

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color as NativeColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.createBitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** One shaped text bitmap and a set of source rectangles, shared by every drawing frame. */
internal class KaraokeRenderer private constructor(
    private val source: Bitmap,
    private val tiles: List<Tile>,
    private val fontPixels: Float,
) {
    private class Tile(val timing: KaraokeGlyphTiming, val source: Rect) {
        val bounds = RectF(source)
        var phase = KaraokeGlyphPhase.Unstarted
        var shadow: LyricBlurMask? = null
    }

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint(bitmapPaint).apply { alpha = (.28f * 255).roundToInt() }
    private val glowPaint = Paint(bitmapPaint).apply {
        colorFilter = PorterDuffColorFilter(NativeColor.WHITE, PorterDuff.Mode.SRC_IN)
    }
    private val gradient = LinearGradient(0f, 0f, 1f, 0f, NativeColor.WHITE, NativeColor.TRANSPARENT, Shader.TileMode.CLAMP)
    private val gradientTransform = Matrix()
    private val maskPaint = Paint().apply {
        shader = gradient
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val glowRadius = fontPixels * .24f
    private val lightLayer = if (Build.VERSION.SDK_INT >= 31) GlowLayer(source.width, source.height, glowRadius) else null

    fun draw(canvas: Canvas, time: Double, reducedMotion: Boolean) {
        var hasGlow = false
        for (tile in tiles) {
            tile.phase = tile.timing.phase(time, reducedMotion)
            hasGlow = hasGlow || tile.phase.isGlowing
        }
        val hardwareGlow = hasGlow && lightLayer != null && canvas.isHardwareAccelerated
        if (hardwareGlow && Build.VERSION.SDK_INT >= 31) lightLayer?.draw(canvas) { layer ->
            for (tile in tiles) {
                if (!tile.phase.isGlowing) continue
                glowPaint.alpha = (tile.phase.glow * .65f * 255).roundToInt()
                layer.withTileTransform(tile) { drawRevealed(layer, tile, glowPaint) }
            }
        }
        for (tile in tiles) canvas.withTileTransform(tile) {
            val reveal = tile.phase.reveal
            if (reveal < 1f) canvas.drawBitmap(source, tile.source, tile.bounds, dimPaint)
            if (reveal > 0f) {
                if (!hardwareGlow && tile.phase.isGlowing) drawCachedShadow(canvas, tile)
                drawRevealed(canvas, tile, bitmapPaint)
            }
        }
    }

    private val KaraokeGlyphPhase.isGlowing: Boolean get() = reveal > 0f && glow > .004f

    private inline fun Canvas.withTileTransform(tile: Tile, draw: () -> Unit) {
        val phase = tile.phase
        if (phase.lift == 0f && phase.emphasis == 0f) {
            draw()
            return
        }
        val save = save()
        translate(0f, -phase.lift * fontPixels * .065f)
        val scale = 1f + phase.emphasis * .075f
        if (scale != 1f) scale(scale, scale, tile.bounds.centerX(), tile.bounds.centerY())
        draw()
        restoreToCount(save)
    }

    private fun drawRevealed(canvas: Canvas, tile: Tile, paint: Paint) {
        val bounds = tile.bounds
        if (tile.phase.reveal >= 1f) {
            canvas.drawBitmap(source, tile.source, bounds, paint)
            return
        }
        val save = canvas.saveLayer(bounds, null)
        canvas.drawBitmap(source, tile.source, bounds, paint)
        applyWipe(canvas, tile, bounds)
        canvas.restoreToCount(save)
    }

    private fun applyWipe(canvas: Canvas, tile: Tile, layerBounds: RectF) {
        val bounds = tile.bounds
        val feather = minOf(bounds.width() * .45f, fontPixels * .22f)
        val front = bounds.left - feather + (bounds.width() + 2 * feather) * tile.phase.reveal
        gradientTransform.setScale(2 * feather, 1f)
        gradientTransform.postTranslate(front - feather, 0f)
        gradient.setLocalMatrix(gradientTransform)
        canvas.drawRect(layerBounds, maskPaint)
    }

    private fun drawCachedShadow(canvas: Canvas, tile: Tile) {
        val crop = tile.source
        val shadow = tile.shadow ?: run {
            val strip = Bitmap.createBitmap(source, crop.left, crop.top, crop.width(), crop.height())
            blurLyricMask(strip, glowRadius, crop.left, crop.top).also {
                if (strip !== source) strip.recycle()
                tile.shadow = it
            }
        }
        glowPaint.alpha = (tile.phase.glow * .65f * 255).roundToInt()
        if (tile.phase.reveal >= 1f) shadow.draw(canvas, glowPaint)
        else {
            val save = canvas.saveLayer(shadow.bounds, null)
            shadow.draw(canvas, glowPaint)
            applyWipe(canvas, tile, shadow.bounds)
            canvas.restoreToCount(save)
        }
    }

    @RequiresApi(31)
    private class GlowLayer(width: Int, height: Int, radius: Float) {
        private val padding = ceil(radius * 2 + 2).toInt()
        private val node = RenderNode("Karaoke glow").apply {
            setPosition(-padding, -padding, width + padding, height + padding)
            setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL))
        }

        fun draw(canvas: Canvas, record: (Canvas) -> Unit) {
            val layer = node.beginRecording()
            try {
                layer.translate(padding.toFloat(), padding.toFloat())
                record(layer)
            } finally {
                node.endRecording()
            }
            canvas.drawRenderNode(node)
        }
    }

    companion object {
        fun create(
            text: TextLayoutResult, timings: List<KaraokeGlyphTiming>, fontPixels: Float,
        ): KaraokeRenderer? {
            val (width, height) = text.size
            if (timings.isEmpty() || !canRasterizeLyrics(width, height)) return null
            val tiles = timings.mapNotNull { timing ->
                val line = text.getLineForOffset(timing.start)
                val end = minOf(timing.end, text.getLineEnd(line, visibleEnd = true))
                if (end <= timing.start) return@mapNotNull null
                var left = Float.POSITIVE_INFINITY
                var right = Float.NEGATIVE_INFINITY
                for (index in timing.start until end) {
                    val bounds = text.getBoundingBox(index)
                    left = minOf(left, bounds.left)
                    right = maxOf(right, bounds.right)
                }
                val crop = Rect(
                    floor(left).toInt().coerceIn(0, width),
                    floor(text.getLineTop(line)).toInt().coerceIn(0, height),
                    ceil(right).toInt().coerceIn(0, width),
                    ceil(text.getLineBottom(line)).toInt().coerceIn(0, height),
                )
                if (crop.isEmpty) null else Tile(timing, crop)
            }
            if (tiles.isEmpty()) return null
            val bitmap = createBitmap(width, height)
            text.multiParagraph.paint(ComposeCanvas(Canvas(bitmap)), color = Color.White)
            return KaraokeRenderer(bitmap, tiles, fontPixels)
        }
    }
}

internal class LyricBlurMask(private val bitmap: Bitmap, left: Int, top: Int) {
    val bounds = RectF(left.toFloat(), top.toFloat(), (left + bitmap.width).toFloat(), (top + bitmap.height).toFloat())

    fun draw(canvas: Canvas, paint: Paint) {
        canvas.drawBitmap(bitmap, null, bounds, paint)
    }
}

internal fun blurLyricMask(bitmap: Bitmap, radius: Float, left: Int = 0, top: Int = 0): LyricBlurMask {
    val origin = IntArray(2)
    val paint = Paint().apply { maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) }
    val mask = bitmap.extractAlpha(paint, origin)
    return LyricBlurMask(mask, left + origin[0], top + origin[1])
}

internal fun canRasterizeLyrics(width: Int, height: Int): Boolean =
    width in 1..8192 && height in 1..8192 && width.toLong() * height <= 2_500_000
