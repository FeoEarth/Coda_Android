package org.feoearth.coda

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Color as PixelColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private val silentBands = List(PLAYBACK_BANDS) { 0f }
private data class CoverTexture(val base: ImageBitmap, val feathered: ImageBitmap)
private data class CoverMotion(val time: Float = 0f, val bass: Float = 0f, val mids: Float = 0f, val treble: Float = 0f)

@Composable
internal fun FluidArtwork(url: String?, expanded: Boolean, playing: Boolean) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val texture = produceState<CoverTexture?>(null, context, url, dark) {
        // Keep the previous cover visible while the next one is fetched and softened.
        value = if (url == null) null else try {
            val request = ImageRequest.Builder(context).data(coverUrl(url, 128))
                .size(40, 40).precision(Precision.EXACT).allowHardware(false).build()
            val bitmap = context.imageLoader.execute(request).image?.toBitmap()
            bitmap?.let { withContext(Dispatchers.Default) { softenCover(it, dark) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val animated = expanded && ValueAnimator.areAnimatorsEnabled()
    val levels = if (animated && playing) playbackSpectrum.collectAsStateWithLifecycle(silentBands) else null
    val motion = remember { mutableStateOf(CoverMotion()) }
    val bands = remember { FloatArray(PLAYBACK_BANDS) }
    LaunchedEffect(animated, playing, lifecycle, levels) {
        if (!animated) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var lastFrame = 0L
            while (playing || bands.any { it > .006f }) {
                withFrameNanos { now ->
                    if (lastFrame == 0L) lastFrame = now
                    if (now - lastFrame >= 32_000_000L) {
                        val elapsed = ((now - lastFrame) / 1_000_000_000f).coerceAtMost(.08f)
                        lastFrame = now
                        val target = levels?.value ?: silentBands
                        for (i in bands.indices) {
                            val response = if (target[i] > bands[i]) 8f else 4f
                            bands[i] += (target[i] - bands[i]) * elapsed * response
                        }
                        val bass = bands[0] * .6f + bands[1] * .4f
                        val time = motion.value.time + if (playing) elapsed * (1.47f + bass * .42f) else 0f
                        motion.value = CoverMotion(time, bass, (bands[2] + bands[3]) / 2, (bands[4] + bands[5]) / 2)
                    }
                }
            }
            motion.value = CoverMotion(time = motion.value.time)
        }
    }

    AnimatedContent(texture.value, Modifier.fillMaxSize(), transitionSpec = {
        fadeIn(tween(480)) togetherWith ExitTransition.KeepUntilTransitionsFinished
    }, label = "Playback background") { cover ->
        Spacer(Modifier.fillMaxSize().drawWithCache {
            val shade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = if (dark) .24f else .18f)))
            val neutral = Brush.radialGradient(listOf(Color(0xFF4A475D), Color(0xFF22202B)),
                center = Offset(size.width * .44f, size.height * .39f), radius = size.maxDimension.coerceAtLeast(1f) * .86f)
            onDrawBehind {
                if (cover == null) drawRect(neutral) else drawCoverLayers(cover, motion.value)
                drawRect(shade)
            }
        })
    }
}

private fun softenCover(source: Bitmap, dark: Boolean): CoverTexture {
    val width = source.width
    val height = source.height
    val pixels = IntArray(width * height)
    val softened = IntArray(pixels.size)
    val feathered = IntArray(pixels.size)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    val kernel = intArrayOf(1, 4, 6, 4, 1)
    val brightness = if (dark) .73f else .91f
    val ceiling = if (dark) .64f else .73f
    val scale = brightness / (256 * 255)
    for (y in 0 until height) {
        val fadeY = feather((y + .5f) / height)
        for (x in 0 until width) {
            var red = 0
            var green = 0
            var blue = 0
            for (dy in -2..2) {
                val row = (y + dy).coerceIn(0, height - 1) * width
                for (dx in -2..2) {
                    val weight = kernel[dy + 2] * kernel[dx + 2]
                    val pixel = pixels[row + (x + dx).coerceIn(0, width - 1)]
                    red += PixelColor.red(pixel) * weight
                    green += PixelColor.green(pixel) * weight
                    blue += PixelColor.blue(pixel) * weight
                }
            }
            val luma = (red * .299f + green * .587f + blue * .114f) * scale
            val r = (luma + (red * scale - luma) * 1.55f).coerceAtLeast(.015f)
            val g = (luma + (green * scale - luma) * 1.55f).coerceAtLeast(.015f)
            val b = (luma + (blue * scale - luma) * 1.55f).coerceAtLeast(.015f)
            val tone = 255 * minOf(1f, ceiling / maxOf(r, g, b))
            val color = PixelColor.rgb((r * tone).roundToInt(), (g * tone).roundToInt(), (b * tone).roundToInt())
            val alpha = (255 * fadeY * feather((x + .5f) / width)).roundToInt()
            softened[y * width + x] = color
            feathered[y * width + x] = (alpha shl 24) or (color and 0xFFFFFF)
        }
    }
    return CoverTexture(
        Bitmap.createBitmap(softened, width, height, Bitmap.Config.ARGB_8888).asImageBitmap(),
        Bitmap.createBitmap(feathered, width, height, Bitmap.Config.ARGB_8888).asImageBitmap(),
    )
}

private fun feather(position: Float): Float {
    val edge = (minOf(position, 1f - position) / .22f).coerceIn(0f, 1f)
    return edge * edge * (3f - 2f * edge)
}

private fun DrawScope.drawCoverLayers(cover: CoverTexture, motion: CoverMotion) {
    if (size.minDimension <= 0f) return
    val time = motion.time
    val degrees = 180f / Math.PI.toFloat()
    val center = this.center
    val shortSide = size.minDimension
    val longSide = size.maxDimension
    val zoom = 1f + motion.bass * .065f
    drawCover(cover.base, center, hypot(size.width, size.height) * zoom, time * .065f * degrees)

    val spread = .12f + motion.mids * .045f
    val second = center + Offset(-.36f + sin(time * .09f + 1f) * spread, -.27f + cos(time * .07f + 1f) * spread) * longSide
    val third = center + Offset(.32f + sin(time * .09f + 2f) * spread, .30f + cos(time * .07f + 2f) * spread) * longSide
    drawCover(cover.feathered, second, longSide * zoom, (1.7f - time * .085f) * degrees, .78f)
    drawCover(cover.feathered, third, longSide * zoom, (3.8f + time * .055f) * degrees, .78f)

    val wide = ((size.width / size.height - 1f) / .6f).coerceIn(0f, 1f)
    val motifCenter = Offset(size.width * (.5f + .15f * wide), size.height * .48f) +
        Offset(sin(time * .27f) * .085f, sin(time * .21f) * .055f) * shortSide
    val aspect = cover.base.width.toFloat() / cover.base.height
    val motifSize = shortSide * 1.42f * (1f + motion.bass * .06f + motion.treble * .018f)
    drawCover(cover.feathered, motifCenter, motifSize, sin(time * .19f) * .11f * degrees, .54f, aspect)
}

private fun DrawScope.drawCover(
    image: ImageBitmap, center: Offset, side: Float, angle: Float, alpha: Float = 1f, aspect: Float = 1f,
) {
    withTransform({
        translate(center.x, center.y)
        rotate(angle, Offset.Zero)
        scale(side * minOf(aspect, 1f) / image.width, side / maxOf(aspect, 1f) / image.height, Offset.Zero)
        translate(-image.width / 2f, -image.height / 2f)
    }) {
        drawImage(image, dstSize = IntSize(image.width, image.height), alpha = alpha, filterQuality = FilterQuality.Low)
    }
}
