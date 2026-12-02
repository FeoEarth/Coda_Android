package org.feoearth.coda

import android.animation.ValueAnimator
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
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
import kotlin.math.cos
import kotlin.math.sin

private val restingColors = listOf(
    Color(0xFF353349), Color(0xFF545267), Color(0xFF48445C),
    Color(0xFF35364E), Color(0xFF3E374F), Color(0xFF343244),
)
private val silentBands = List(PLAYBACK_BANDS) { 0f }

@Composable
internal fun FluidArtwork(url: String?, expanded: Boolean, playing: Boolean) {
    val context = LocalContext.current
    val colors = produceState(restingColors, context, url) {
        value = restingColors
        if (url != null) {
            try {
                val request = ImageRequest.Builder(context).data(coverUrl(url, 128))
                    .size(24, 24).precision(Precision.EXACT).allowHardware(false).build()
                val bitmap = context.imageLoader.execute(request).image?.toBitmap()
                if (bitmap != null) {
                    value = List(PLAYBACK_BANDS) { region ->
                        val x = (region % 3 * 2 + 1) * bitmap.width / 6
                        val y = (region / 3 * 2 + 1) * bitmap.height / 4
                        Color(bitmap.getPixel(x, y))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the neutral palette if this cover cannot be decoded.
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val motion = expanded && ValueAnimator.areAnimatorsEnabled()
    val bands = if (motion && playing) playbackSpectrum.collectAsStateWithLifecycle(silentBands) else null
    val time = remember { mutableFloatStateOf(0f) }
    val energy = remember { FloatArray(PLAYBACK_BANDS) }
    LaunchedEffect(motion, playing, lifecycle, bands) {
        if (!motion) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var previous = 0L
            while (playing || energy.any { it > .006f }) {
                withFrameNanos { now ->
                    if (previous == 0L) previous = now
                    if (now - previous >= 32_000_000L) {
                        val dt = ((now - previous) / 1_000_000_000f).coerceAtMost(.08f)
                        previous = now
                        val target = bands?.value ?: silentBands
                        for (i in energy.indices) {
                            val smoothing = if (energy[i] < target[i]) 8f else 4f
                            energy[i] += (target[i] - energy[i]) * dt * smoothing
                        }
                        time.floatValue += dt * if (playing) .22f else .07f
                    }
                }
            }
        }
    }
    Crossfade(colors.value, modifier = Modifier.fillMaxSize().clip(RectangleShape),
        animationSpec = tween(480), label = "cover palette") { palette ->
        Canvas(Modifier.fillMaxSize()) {
            drawFluid(palette, if (motion) time.floatValue else 0f, if (motion) energy else null)
        }
    }
}

private fun DrawScope.drawFluid(colors: List<Color>, phase: Float, energy: FloatArray?) {
    drawRect(Color(0xFF282631))
    val width = size.width
    val height = size.height
    for (i in colors.indices) {
        val strength = energy?.get(i) ?: 0f
        val angle = phase * (1f + .16f * i) + i * 2.4f
        val center = Offset(
            width * (.17f + (i % 3) * .32f + cos(angle) * (.16f + strength * .095f)),
            height * (.27f + (i / 3) * .45f + sin(angle) * (.15f + strength * .065f)),
        )
        drawCircle(
            Brush.radialGradient(
                listOf(colors[i], colors[i].copy(alpha = .55f), colors[i].copy(alpha = 0f)),
                center = center, radius = size.maxDimension * (.49f + strength * .12f),
            ),
            center = center, radius = size.maxDimension * (.49f + strength * .12f),
        )
    }
    drawRect(Brush.verticalGradient(listOf(
        Color.Black.copy(alpha = .38f), Color.Black.copy(alpha = .48f), Color.Black.copy(alpha = .78f),
    )))
}
