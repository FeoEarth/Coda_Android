// Original Coda materials ported to Compose. Backdrop by Kyant0, Apache-2.0.
package org.feoearth.coda

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.roundToInt

internal enum class GlassRole(val blurRadius: Int, val lensDepth: Int, val face: Float, val shadow: Int) {
    Floating(12, 18, .19f, 5), Sidebar(19, 10, .32f, 5),
    Control(9, 12, .25f, 0), Search(13, 12, .25f, 0), Selection(6, 12, .20f, 0),
    Menu(24, 11, .63f, 8), Toast(17, 8, .62f, 7), Panel(21, 10, .66f, 10),
}

/** Continuous visual corners with the radius metadata used by Backdrop's lens. */
internal class ContinuousGlassShape(private val corner: CornerSize, private val fullRadius: Boolean = false) : CornerBasedShape(corner, corner, corner, corner) {
    constructor(radius: Dp, fullRadius: Boolean = false) : this(CornerSize(radius), fullRadius)

    override fun createOutline(size: Size, topStart: Float, topEnd: Float, bottomEnd: Float, bottomStart: Float,
        layoutDirection: LayoutDirection): Outline = ContinuousArtworkShape(topStart.dp, fullRadius).createOutline(size, layoutDirection, Density(1f))

    override fun copy(topStart: CornerSize, topEnd: CornerSize, bottomEnd: CornerSize, bottomStart: CornerSize): CornerBasedShape =
        if (topStart == topEnd && topStart == bottomEnd && topStart == bottomStart) ContinuousGlassShape(topStart, fullRadius)
        else RoundedCornerShape(topStart, topEnd, bottomEnd, bottomStart)

    override fun equals(other: Any?) = other is ContinuousGlassShape && other.corner == corner && other.fullRadius == fullRadius
    override fun hashCode() = 31 * corner.hashCode() + fullRadius.hashCode()
}

internal class GlassSampleState {
    data class Sample(val size: IntSize, val scale: Float, val fresh: Boolean = true)
    private data class Source(val owner: Any, val size: IntSize)

    private var source by mutableStateOf<Source?>(null)
    var sample by mutableStateOf<Sample?>(null)
        private set

    fun bind(owner: Any, size: IntSize) {
        val binding = Source(owner, size)
        if (source == binding) return
        sample = null
        source = binding
    }

    fun owns(owner: Any) = source?.owner === owner

    fun publish(owner: Any, size: IntSize, scale: Float) {
        val binding = source ?: return
        if (binding.owner === owner && binding.size == size) sample = Sample(size, scale)
    }

    fun pause(owner: Any) {
        if (!owns(owner)) return
        Snapshot.withoutReadObservation {
            val last = sample
            if (last?.fresh == true) sample = last.copy(fresh = false)
        }
    }

    fun unbind(owner: Any): Boolean {
        if (!owns(owner)) return false
        sample = null
        source = null
        return true
    }
}

/** One raw recording per scene. Both popup and activity coordinates resolve against the screen. */
internal class GlassRecording(private val layer: GraphicsLayer, private val downsample: GraphicsLayer) : Backdrop {
    private val capture = GlassSampleState()
    private var coordinates by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())
    private var lastScale = 1f

    override val isCoordinatesDependent: Boolean = true

    fun position(token: Any, source: LayoutCoordinates) {
        if (!source.isAttached) return
        capture.bind(token, source.size)
        coordinates = source
    }

    fun pause(token: Any) = capture.pause(token)

    fun DrawScope.recordSource(token: Any, scale: Float, content: () -> Unit) {
        if (!capture.owns(token)) {
            content()
            return
        }
        layer.record { content() }
        drawLayer(layer)
        if (scale < 1f) {
            downsample.compositingStrategy = CompositingStrategy.Offscreen
            downsample.record(size = IntSize((size.width * scale).roundToInt().coerceAtLeast(1),
                (size.height * scale).roundToInt().coerceAtLeast(1))) {
                withTransform({ scale(scale, scale, Offset.Zero) }) { drawLayer(layer) }
            }
        } else if (lastScale < 1f) {
            // Drop the offscreen allocation when turning full-resolution sampling back on.
            downsample.record(size = IntSize(1, 1)) {}
        }
        lastScale = scale
        // Publish after recording both layers. Same-size recordings feed existing
        // drawLayer references, so unchanged metadata must not dirty consumers again.
        capture.publish(token, layer.size, scale)
    }

    fun clear(token: Any) {
        if (!capture.unbind(token)) return
        coordinates = null
        lastScale = 1f
        for (cached in listOf(layer, downsample)) {
            if (!cached.isReleased) cached.record(Density(1f), LayoutDirection.Ltr, IntSize(1, 1)) {}
        }
    }

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        // Even an empty draw must observe the sample so the first recording replays it.
        val sample = capture.sample ?: return
        val source = this@GlassRecording.coordinates?.takeIf { it.isAttached } ?: return
        val target = coordinates?.takeIf { it.isAttached } ?: return
        if (sample.size != source.size || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) return
        val origin = source.screenToLocal(target.localToScreen(Offset.Zero))
        val diagonal = source.screenToLocal(target.localToScreen(Offset(32f, 32f)))
        if (!origin.isSpecified || !diagonal.isSpecified) return
        val scaleX = (diagonal.x - origin.x) / 32f
        val scaleY = (diagonal.y - origin.y) / 32f
        if (scaleX <= .01f || scaleY <= .01f) return
        val ratio = sample.scale
        withTransform({
            scale(1f / (scaleX * ratio), 1f / (scaleY * ratio), Offset.Zero)
            translate(-origin.x * ratio, -origin.y * ratio)
        }) { drawLayer(if (ratio < 1f) downsample else layer) }
    }
}

internal class GlassScene(val recording: GlassRecording?, val haze: HazeState?)

internal val LocalGlassScene = staticCompositionLocalOf<GlassScene?> { null }
internal val LocalGlassMetricsVisible = staticCompositionLocalOf { true }
internal val LocalGlassSampling = staticCompositionLocalOf<() -> Boolean> { { true } }
private val LocalInlineGlass = staticCompositionLocalOf<GlassScene?> { null }

@Composable
internal fun rememberGlassScene(enabled: Boolean = true): GlassScene {
    val runtime = LocalGlassController.current?.runtime
    val recording = if (enabled && runtime?.resumed == true && runtime.tier.usesBackdrop) {
        val layer = rememberGraphicsLayer()
        val downsample = rememberGraphicsLayer()
        remember(layer, downsample) { GlassRecording(layer, downsample) }
    } else null
    val haze = if (enabled && runtime?.resumed == true && runtime.tier == GlassTier.Haze) rememberHazeState(blurEnabled = true) else null
    return remember(recording, haze) { GlassScene(recording, haze) }
}

@Composable
internal fun GlassScene(inline: Boolean = false, enabled: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider((if (inline) LocalInlineGlass else LocalGlassScene) provides rememberGlassScene(enabled), content = content)
}

@Composable
internal fun Modifier.glassSource(enabled: Boolean = true, inline: Boolean = false): Modifier {
    if (!enabled) return this
    val scene = (if (inline) LocalInlineGlass.current else LocalGlassScene.current) ?: return this
    val recording = scene.recording ?: return scene.haze?.let { hazeSource(it) } ?: this
    val tier = LocalGlassController.current?.runtime?.tier
    val scale = when (tier) {
        GlassTier.Reduced -> .70f
        GlassTier.Blur -> .55f
        else -> 1f
    }
    val owner = remember { Any() }
    val sampling = LocalGlassSampling.current
    DisposableEffect(recording, owner) { onDispose { recording.clear(owner) } }
    return onGloballyPositioned { recording.position(owner, it) }.drawWithContent {
        if (!sampling() || size.width < 1f || size.height < 1f || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            // Retain the last recording while the source is covered. The same
            // layer can be refreshed before the glass above it fades back in.
            recording.pause(owner)
            drawContent()
        } else {
            with(recording) { recordSource(owner, scale) { this@drawWithContent.drawContent() } }
        }
    }
}

@Composable
internal fun FloatingGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    role: GlassRole = GlassRole.Floating,
    content: @Composable BoxScope.() -> Unit,
) = CompatibleGlassSurface(modifier, shape, role, live = true, blocksTouches = true) {
    val scope = this
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { scope.content() }
}

@Composable
internal fun CompatibleGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    role: GlassRole = GlassRole.Control,
    live: Boolean = false,
    interactive: Boolean = false,
    blocksTouches: Boolean = false,
    dragging: () -> Boolean = { false },
    content: @Composable BoxScope.() -> Unit = {},
) {
    val touch = remember { GlassTouch() }
    val motion = ValueAnimator.areAnimatorsEnabled()
    val press by animateFloatAsState(if (motion && (touch.down || dragging())) 1f else 0f,
        if (motion) spring(.68f, 440f) else snap(), label = "Glass press")
    val observation = if (motion && (interactive || role == GlassRole.Floating || role == GlassRole.Sidebar)) {
        Modifier.trackGlassTouch(touch)
    } else Modifier
    Box(modifier.then(observation)) {
        val barrier = if (blocksTouches) Modifier.pointerInput(shape) {
            // This hit target is underneath the controls and observes gaps only.
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        } else Modifier
        val deformation = if (interactive || role == GlassRole.Selection) Modifier.graphicsLayer {
            val amount = press
            scaleX = 1f + amount * (.045f + touch.displacement.x * .020f)
            scaleY = 1f + amount * (.035f + touch.displacement.y * .020f)
        } else Modifier
        val shadow = if (role.shadow > 0) Modifier.shadow(role.shadow.dp, shape, clip = false) else Modifier
        Spacer(Modifier.matchParentSize().then(deformation).then(shadow).clip(shape).then(barrier)
            .glassMaterial(shape, role, live, touch, glow = { press }))
        content()
    }
}

private class GlassTouch {
    var down by mutableStateOf(false)
    var light by mutableStateOf(Offset.Unspecified)
    var displacement by mutableStateOf(Offset.Zero)
}

private fun Modifier.trackGlassTouch(touch: GlassTouch) = pointerInput(touch) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        touch.light = first.position
        touch.displacement = Offset.Zero
        touch.down = true
        try {
            do {
                val next = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == first.id } ?: break
                if (!next.pressed) break
                touch.light = next.position
                val delta = (next.position - first.position) / 100f
                touch.displacement = Offset(delta.x.coerceIn(-1f, 1f), delta.y.coerceIn(-1f, 1f))
            } while (true)
        } finally {
            touch.down = false
            touch.displacement = Offset.Zero
        }
    }
}

@OptIn(ExperimentalHazeApi::class)
@Composable
private fun Modifier.glassMaterial(shape: Shape, role: GlassRole, live: Boolean, touch: GlassTouch, glow: () -> Float): Modifier {
    val controller = LocalGlassController.current
    val runtime = controller?.runtime ?: GlassRuntime()
    val measureFrames = LocalGlassMetricsVisible.current
    val tier = if (runtime.resumed) runtime.tier else GlassTier.Translucent
    val scene = if (live) LocalGlassScene.current else LocalInlineGlass.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val base = if (dark) Color(0xFF202023) else Color(0xFFFBFAFC)
    val selection = role == GlassRole.Selection
    val face = role.face + if (dark) .08f else 0f
    val resting = when {
        selection -> colors.onSurface.copy(alpha = if (dark) .15f else .10f)
        runtime.reduceTransparency -> base
        role == GlassRole.Control || role == GlassRole.Search -> colors.onSurface.copy(alpha = if (dark) .16f else .08f)
        else -> base.copy(alpha = if (dark) .93f else .95f)
    }
    if (measureFrames && controller != null) DisposableEffect(controller) {
        controller.surfaceOpened()
        onDispose { controller.surfaceClosed() }
    }
    val lensEnabled = tier.usesLens && shape is CornerBasedShape
    val raw = when {
        !tier.usesBackdrop -> null
        selection -> null
        scene?.recording != null -> scene.recording
        tier < GlassTier.Reduced -> null
        // Chrome over a flat page samples the page tone. It needs no extra recording or blur.
        else -> rememberCanvasBackdrop { drawRect(colors.background) }
    }
    val haze = scene?.haze?.takeIf { tier == GlassTier.Haze && !selection }
    val effect = when {
        raw != null -> {
            val liveRecording = raw is GlassRecording
            val backdrop = if (liveRecording) {
                val recording by rememberUpdatedState(raw)
                remember {
                    object : Backdrop {
                        override val isCoordinatesDependent: Boolean = true
                        override fun DrawScope.drawBackdrop(
                            density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?,
                        ) = with(recording) { drawBackdrop(density, coordinates, layerBlock) }
                    }
                }
            } else raw
            drawBackdrop(backdrop, shape = { shape }, highlight = null, shadow = null, effects = {
                try {
                    if (liveRecording) {
                        if (tier == GlassTier.Full) vibrancy()
                        blur((role.blurRadius * if (tier == GlassTier.Reduced) .78f else 1f).dp.toPx())
                    }
                } catch (_: RuntimeException) {
                    controller?.effectFailed(lens = false)
                }
                if (lensEnabled) {
                    try {
                        val edge = minOf(size.minDimension * .34f, role.lensDepth.dp.toPx())
                        val amount = if (tier == GlassTier.Full) 1.20f else .58f
                        lens(edge, edge * amount, depthEffect = tier == GlassTier.Full,
                            chromaticAberration = tier == GlassTier.Full && role != GlassRole.Sidebar)
                    } catch (_: RuntimeException) {
                        controller?.effectFailed(lens = true)
                    }
                }
            }, onDrawBehind = { drawRect(resting) }, onDrawSurface = {
                drawRect(base.copy(alpha = face))
            })
        }
        haze != null -> {
            val style = remember(role, base, resting) {
                HazeStyle(backgroundColor = base, tint = HazeTint(base.copy(alpha = .62f)),
                    blurRadius = role.blurRadius.dp, noiseFactor = .012f, fallbackTint = HazeTint(resting))
            }
            hazeEffect(haze, style) { inputScale = HazeInputScale.Fixed(.5f) }
        }
        else -> drawWithContent {
            drawRect(resting)
            drawContent()
        }
    }
    return effect.legacyGlassLighting(shape, dark, touch, glow, highContrast = runtime.reduceTransparency)
}

private fun Modifier.legacyGlassLighting(
    shape: Shape, dark: Boolean, touch: GlassTouch, glow: () -> Float, highContrast: Boolean,
) = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val edge = Brush.linearGradient(listOf(Color.White.copy(alpha = if (dark) .28f else .58f),
        Color.White.copy(alpha = if (dark) .04f else .10f), Color.White.copy(alpha = if (dark) .14f else .30f)))
    val reflection = Brush.linearGradient(listOf(Color.White.copy(alpha = if (dark) .07f else .14f),
        Color.White.copy(alpha = .01f), Color.Black.copy(alpha = if (dark) .06f else .02f)))
    val rim = Stroke(1.dp.toPx() * 1.3f)
    val radius = maxOf(44.dp.toPx(), minOf(size.maxDimension, 260.dp.toPx()) * .55f)
    onDrawWithContent {
        drawContent()
        if (!highContrast) drawOutline(outline, reflection)
        drawOutline(outline, edge, style = rim)
        val intensity = glow()
        if (intensity > .005f && !highContrast) {
            val point = touch.light.takeIf { it.isSpecified } ?: center
            val spot = Brush.radialGradient(listOf(Color.White.copy(alpha = (if (dark) .16f else .28f) * intensity),
                Color.Transparent), point, radius)
            drawOutline(outline, spot)
            drawOutline(outline, Brush.radialGradient(listOf(Color.White.copy(alpha = .63f * intensity), Color.Transparent),
                point, radius * 1.1f), style = Stroke(2.dp.toPx()))
        }
    }
}
