package org.feoearth.coda

import android.animation.ValueAnimator
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs

private val playerEntrance = CubicBezierEasing(.16f, 1f, .3f, 1f)

/** Screen-space drag tracking. The gesture surface stays still while its child transforms. */
internal fun Modifier.playerVerticalDrag(
    enabled: Boolean,
    acceptDown: (Offset) -> Boolean = { true },
    direction: Int,
    onDrag: (Float) -> Unit = {},
    onEnd: (distance: Float, velocity: Float) -> Unit,
    onCancel: () -> Unit = {},
): Modifier = if (!enabled) this else composed {
    val accepts by rememberUpdatedState(acceptDown)
    val dragBy by rememberUpdatedState(onDrag)
    val release by rememberUpdatedState(onEnd)
    val cancel by rememberUpdatedState(onCancel)
    pointerInput(direction) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!accepts(down.position)) return@awaitEachGesture
            val tracker = VelocityTracker()
            var eligible = true
            val drag = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                val movement = change.position - down.position
                eligible = eligible && abs(movement.y) > abs(movement.x) && movement.y * direction > 0
                if (eligible) change.consume()
            } ?: return@awaitEachGesture
            tracker.addPosition(down.uptimeMillis, down.position)
            tracker.addPosition(drag.uptimeMillis, drag.position)
            var distance = drag.position.y - down.position.y
            dragBy(distance)
            val released = verticalDrag(drag.id) { change ->
                distance += change.position.y - change.previousPosition.y
                tracker.addPosition(change.uptimeMillis, change.position)
                change.consume()
                dragBy(distance)
            }
            if (released) {
                // A brief pause before lifting cancels the fling prediction.
                val up = currentEvent.changes.firstOrNull { it.id == drag.id }
                if (up != null) tracker.addPosition(up.uptimeMillis, up.position)
                release(distance, tracker.calculateVelocity().y)
            } else cancel()
        }
    }
}

@Composable
internal fun PlayerPresentation(
    model: CodaModel, expanded: Boolean, source: Rect?, onNeteaseLogin: () -> Unit,
    openCollection: (CatalogEntry) -> Unit, close: () -> Unit,
) {
    val transition = updateTransition(expanded, label = "Player presentation")
    val reducedMotion = !ValueAnimator.areAnimatorsEnabled()
    val progress by transition.animateFloat(transitionSpec = {
        when {
            reducedMotion -> tween(160)
            targetState -> tween(520, easing = playerEntrance)
            else -> tween(310, easing = FastOutSlowInEasing)
        }
    }, label = "Player progress") { if (it) 1f else 0f }
    if (!transition.currentState && !transition.targetState) return

    val dismiss by rememberUpdatedState(close)
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val window = LocalWindowInfo.current.containerSize
    val safe = WindowInsets.safeDrawing
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val layout = with(density) {
        NowPlayingLayout.forWindow(
            (window.width - safe.getLeft(density, direction) - safe.getRight(density, direction)).coerceAtLeast(0).toDp(),
            (window.height - safe.getTop(density) - safe.getBottom(density)).coerceAtLeast(0).toDp(), tablet,
        )
    }
    val landscape = layout == NowPlayingLayout.Landscape
    val handleBottom = safe.getTop(density) + with(density) {
        (if (landscape) PhoneLandscapePlayerPlan.ContentTop else 34.dp).toPx()
    }
    val handleCenter = (window.width + safe.getLeft(density, direction) - safe.getRight(density, direction)) / 2f
    val handleHalfWidth = with(density) { PhoneLandscapePlayerPlan.HandleTouchWidth.toPx() / 2 }
    val dismissDistance = with(density) { 110.dp.toPx() }
    val predictionDistance = with(density) { 190.dp.toPx() }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (expanded) {
            dragging = false
            dragDistance = 0f
        }
    }
    val pull by animateFloatAsState(dragDistance, if (dragging) snap() else spring(.86f, 273f),
        label = "Player drag")
    val mask = remember { Path() }

    Box(Modifier.fillMaxSize().semantics { paneTitle = "正在播放" }
        .playerVerticalDrag(true, acceptDown = {
            expanded && it.y <= handleBottom && (!landscape || abs(it.x - handleCenter) <= handleHalfWidth)
        }, direction = 1,
            onDrag = {
                dragging = true
                dragDistance = it.coerceAtLeast(0f)
            },
            onEnd = { distance, velocity ->
                if (distance > 0 && (distance > dismissDistance || distance + velocity * .25f > predictionDistance)) {
                    dismiss()
                } else {
                    dragging = false
                    dragDistance = 0f
                }
            },
            onCancel = { dragging = false; dragDistance = 0f }
        )) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val fraction = progress.coerceIn(0f, 1f)
            if (reducedMotion) {
                alpha = fraction * (1f - (pull / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f))
            } else {
                val anchorScale = source?.let { (it.width / size.width.coerceAtLeast(1f)).coerceIn(.05f, 1f) } ?: 1f
                val dragScale = 1f - .14f * (pull / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val scale = lerp(anchorScale, dragScale, fraction)
                scaleX = scale
                scaleY = scale
                translationX = lerp(source?.let { it.center.x - size.width / 2 } ?: 0f, 0f, fraction)
                translationY = lerp(source?.let { it.center.y - size.height / 2 } ?: size.height, pull, fraction)
                alpha = if (source == null) 1f else ((fraction - .04f) / .42f).coerceIn(0f, 1f)
            }
        }.drawWithCache {
            val anchor = source
            val anchorScale = anchor?.let { (it.width / size.width.coerceAtLeast(1f)).coerceIn(.05f, 1f) } ?: 1f
            onDrawWithContent {
                val fraction = progress.coerceIn(0f, 1f)
                if (reducedMotion || (fraction == 1f && pull <= 0f)) {
                    drawContent()
                } else {
                    val maskHeight = lerp(anchor?.let { (it.height / anchorScale).coerceAtMost(size.height) } ?: size.height,
                        size.height, fraction)
                    val inset = (size.height - maskHeight) / 2
                    val anchorRadius = anchor?.let { it.height / (2 * anchorScale) } ?: 0f
                    val dragRadius = 36.dp.toPx() * (pull / 40.dp.toPx()).coerceIn(0f, 1f)
                    val radius = lerp(anchorRadius, dragRadius, fraction).coerceIn(0f, maskHeight / 2)
                    mask.rewind()
                    mask.addRoundRect(RoundRect(Rect(0f, inset, size.width, size.height - inset), CornerRadius(radius)))
                    clipPath(mask) { this@onDrawWithContent.drawContent() }
                }
            }
        }) {
            val moving = transition.isRunning || transition.currentState != transition.targetState || dragging
            PlayerScreen(model, expanded, moving, dismiss, onNeteaseLogin, openCollection)
        }
    }
}
