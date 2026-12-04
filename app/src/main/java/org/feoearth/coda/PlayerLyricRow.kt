package org.feoearth.coda

import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.Paint
import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap

private val LyricEaseOut = CubicBezierEasing(0f, 0f, .58f, 1f)
private val LyricBlurEasing = CubicBezierEasing(.33f, 0f, .2f, .1f)

@Composable
internal fun PlayerLyricRow(
    line: LyricLine, timings: List<KaraokeGlyphTiming>, index: Int, distance: Int, active: Boolean,
    browsing: Boolean, seekTarget: Boolean, fontSize: Int, width: Int, measurer: TextMeasurer,
    showTranslation: Boolean, showRomanization: Boolean, reduceMotion: Boolean, highContrast: Boolean,
    suppressBlur: Boolean, readTime: () -> Double, scrollOffset: () -> Float, seek: () -> Unit,
) {
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val romanization = line.romanization?.takeIf { showRomanization }
    val translation = line.translation?.takeIf { showTranslation }
    val mainText = line.text.ifEmpty { "♪" }
    val spokenText = remember(mainText, translation, romanization) {
        AnnotatedString(listOfNotNull(romanization, mainText, translation).joinToString("\n"))
    }
    val ink = remember(measurer, mainText, romanization, translation, width, fontSize, density) {
        val constraints = Constraints(maxWidth = width.coerceAtLeast(1))
        val annotationStyle = TextStyle(fontSize = (if (romanization != null) 16 else 20).sp, fontWeight = FontWeight.Bold)
        LyricRowInk(
            main = measurer.measure(mainText, style = TextStyle(fontSize = fontSize.sp, fontWeight = FontWeight.Bold),
                constraints = constraints),
            reading = romanization?.let { measurer.measure(it, style = annotationStyle, constraints = constraints) },
            translation = translation?.let { measurer.measure(it, style = annotationStyle, constraints = constraints) },
            width = width,
            readingGap = with(density) { 5.dp.roundToPx() },
            translationGap = with(density) { 7.dp.roundToPx() },
            translationBottom = with(density) { 4.dp.roundToPx() },
            shadowRadius = with(density) { 12.dp.toPx() },
        )
    }
    val timed = timings.isNotEmpty()
    val karaoke = remember(ink, timings, active, density, fontSize) {
        if (active && timed) lazy { KaraokeRenderer.create(ink.main, timings, with(density) { fontSize.sp.toPx() }) } else null
    }
    val appearance = LyricRowAppearance.resolve(distance, active, browsing, seekTarget, highContrast)
    val rowOpacity by animateFloatAsState(appearance.alpha, when {
        reduceMotion -> snap()
        browsing -> tween(350, easing = LyricEaseOut)
        else -> spring(dampingRatio = .9f, stiffness = 100f, visibilityThreshold = .001f)
    }, label = "Lyric opacity")
    val scale by animateFloatAsState(appearance.scale, if (reduceMotion) snap() else
        spring(dampingRatio = .9f, stiffness = 100f, visibilityThreshold = .001f), label = "Lyric scale")
    val targetBlur = if (suppressBlur) 0f else appearance.blur
    val animatedBlur by animateFloatAsState(targetBlur, if (reduceMotion || suppressBlur) snap() else
        tween(120, easing = LyricBlurEasing), label = "Lyric blur")

    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed && !reduceMotion) .96f else 1f,
        if (reduceMotion) snap() else tween(if (pressed) 100 else 380, easing = LyricEaseOut), label = "Lyric press")
    val pressFill by animateFloatAsState(if (pressed || seekTarget) .12f else 0f,
        if (reduceMotion) snap() else tween(if (pressed) 100 else 280, easing = LyricEaseOut), label = "Lyric seek feedback")

    Canvas(
        Modifier.fillMaxWidth().height(with(density) { ink.height.toDp() })
            .testTag("syncedLyricLine-$index")
            .semantics { selected = active; text = spokenText }
            .graphicsLayer { translationY = scrollOffset() }
            .clickable(interactionSource = interactions, indication = null, role = Role.Button,
                onClickLabel = "跳转到这句歌词", onClick = seek)
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .drawBehind {
                if (pressFill > 0f) {
                    val pad = 8.dp.toPx()
                    drawRoundRect(Color.White.copy(alpha = pressFill), topLeft = Offset(0f, -pad),
                        size = Size(size.width, size.height + pad * 2), cornerRadius = CornerRadius(16.dp.toPx()))
                }
            }
            .graphicsLayer {
                alpha = rowOpacity.coerceIn(0f, 1f)
                transformOrigin = TransformOrigin(if (rtl) 1f else 0f, .5f)
                scaleX = scale
                scaleY = scale
                val radius = if (suppressBlur) 0f else animatedBlur.dp.toPx()
                renderEffect = if (Build.VERSION.SDK_INT >= 31 && radius > .01f) {
                    BlurEffect(radius, radius, TileMode.Decal)
                } else null
            },
    ) {
        drawIntoCanvas { canvas ->
            val renderer = karaoke?.value
            val blur = if (Build.VERSION.SDK_INT < 31 && !suppressBlur && !active) animatedBlur.dp.toPx() else 0f
            if (blur > .01f && ink.drawLegacyBlur(canvas.nativeCanvas, blur, targetBlur.dp.toPx(), timed)) return@drawIntoCanvas
            ink.draw(canvas, active, timed, renderer, if (renderer != null) readTime() else 0.0, reduceMotion)
        }
    }
}

private class LyricRowInk(
    val main: TextLayoutResult,
    private val reading: TextLayoutResult?,
    private val translation: TextLayoutResult?,
    private val width: Int,
    readingGap: Int,
    translationGap: Int,
    translationBottom: Int,
    shadowRadius: Float,
) {
    private val mainTop = reading?.let { it.size.height + readingGap } ?: 0
    private val translationTop = mainTop + main.size.height + translationGap
    val height = translation?.let { translationTop + it.size.height + translationBottom } ?: mainTop + main.size.height
    private val shadow = Shadow(Color.White.copy(alpha = .14f), blurRadius = shadowRadius)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = android.graphics.Color.WHITE }
    private var restingMask: Bitmap? = null
    private var blurredMask: LyricBlurMask? = null
    private var maskRadius = 0f
    private var maskTimed = false

    fun draw(canvas: ComposeCanvas, active: Boolean, timed: Boolean, karaoke: KaraokeRenderer?, time: Double, reduced: Boolean) {
        val annotation = Color.White.copy(alpha = if (active) .76f else .25f)
        val glow = shadow.takeIf { active && !timed }
        reading?.multiParagraph?.paint(canvas, color = annotation, shadow = glow)
        canvas.save()
        canvas.translate(0f, mainTop.toFloat())
        if (karaoke != null) karaoke.draw(canvas.nativeCanvas, time, reduced)
        else main.multiParagraph.paint(canvas, color = Color.White.copy(alpha = if (timed && !active) .25f else 1f), shadow = glow)
        canvas.restore()
        translation?.let {
            canvas.save()
            canvas.translate(0f, translationTop.toFloat())
            it.multiParagraph.paint(canvas, color = annotation, shadow = glow)
            canvas.restore()
        }
    }

    /** Pre-RenderEffect Android blends cached Gaussian masks without filtering on every frame. */
    fun drawLegacyBlur(canvas: NativeCanvas, radius: Float, targetRadius: Float, timed: Boolean): Boolean {
        if (!canRasterizeLyrics(width, height)) return false
        val source = restingMask?.takeIf { maskTimed == timed } ?: createBitmap(width, height, Bitmap.Config.ALPHA_8)
            .also { bitmap ->
                draw(ComposeCanvas(NativeCanvas(bitmap)), active = false, timed = timed, karaoke = null, time = 0.0, reduced = true)
                restingMask = bitmap
                blurredMask = null
                maskRadius = 0f
                maskTimed = timed
            }
        val settledRadius = if (radius > targetRadius) maxOf(radius, maskRadius) else targetRadius
        val blur = blurredMask?.takeIf { maskRadius == settledRadius } ?: blurLyricMask(source, settledRadius).also {
            blurredMask = it
            maskRadius = settledRadius
        }
        val blend = (radius / settledRadius).coerceIn(0f, 1f)
        if (blend < 1f) {
            bitmapPaint.alpha = ((1f - blend) * 255).toInt()
            canvas.drawBitmap(source, 0f, 0f, bitmapPaint)
        }
        bitmapPaint.alpha = (blend * 255).toInt()
        blur.draw(canvas, bitmapPaint)
        return true
    }
}
