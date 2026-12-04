package org.feoearth.coda

import android.animation.ValueAnimator
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Screen-space drag tracking. The gesture surface stays still while its child transforms. */
internal fun Modifier.playerVerticalDrag(
    enabled: Boolean,
    acceptDown: (Offset) -> Boolean = { true },
    direction: Int,
    onDrag: (Float) -> Unit = {},
    onEnd: (distance: Float, velocity: Float) -> Unit,
    onCancel: () -> Unit = {},
    coordinateSpace: Any? = null,
): Modifier = if (!enabled) this else composed {
    val accepts by rememberUpdatedState(acceptDown)
    val dragBy by rememberUpdatedState(onDrag)
    val release by rememberUpdatedState(onEnd)
    val cancel by rememberUpdatedState(onCancel)
    pointerInput(direction, coordinateSpace) {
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
            tracker.addPointerInputChange(down)
            tracker.addPointerInputChange(drag)
            var distance = drag.position.y - down.position.y
            dragBy(distance)
            var completed = false
            try {
                val released = verticalDrag(drag.id) { change ->
                    distance += change.position.y - change.previousPosition.y
                    tracker.addPointerInputChange(change)
                    change.consume()
                    dragBy(distance)
                }
                if (released) {
                    // A brief pause before lifting cancels the fling prediction.
                    val up = currentEvent.changes.firstOrNull { it.id == drag.id }
                    if (up != null) tracker.addPointerInputChange(up)
                    completed = true
                    release(distance, tracker.calculateVelocity().y)
                }
            } finally {
                if (!completed) cancel()
            }
        }
    }
}

@Composable
internal fun PlayerPresentation(
    model: CodaModel, expanded: Boolean, dock: PlayerDockAnchor?, motion: PlayerZoomMotion,
    onNeteaseLogin: () -> Unit, openCollection: (CatalogEntry) -> Unit, reopen: () -> Unit, close: () -> Unit,
) {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val source = dock?.takeIf { it.isIn(window) }
    val reduced = rememberPlayerReduceMotion()
    val collapsed = PlayerZoomGeometry.collapsed(source?.bounds, window, with(density) { source?.cornerRadius?.toPx() })
    val epoch = motion.epoch
    val readyToHandOff by rememberUpdatedState {
        motion.geometry.canHandOffTo(collapsed.takeIf { source != null }, window)
    }
    LaunchedEffect(expanded, if (reduced) epoch else 0, reduced) {
        motion.animateOpacity(expanded, reduced, epoch) { readyToHandOff() }
    }
    LaunchedEffect(expanded, collapsed, epoch, reduced) { motion.animateGeometry(expanded, collapsed, reduced, epoch) }
    if (!expanded && !motion.visible) return

    val foregroundOpacity = remember(motion, reduced) { { if (reduced) 1f else motion.geometry.pose.foregroundOpacity } }
    val freezeRenderer by remember(motion, expanded, reduced) {
        derivedStateOf {
            !expanded || if (reduced) motion.opacity < 1f else motion.moving && !motion.geometry.pose.nearFullScreen
        }
    }
    val dismiss by rememberUpdatedState(close)
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val layout = with(density) {
        NowPlayingLayout.forWindow(
            (window.width - safe.getLeft(density, direction) - safe.getRight(density, direction)).coerceAtLeast(0).toDp(),
            (window.height - safe.getTop(density) - safe.getBottom(density)).coerceAtLeast(0).toDp(), tablet,
        )
    }
    val landscape = layout == NowPlayingLayout.Landscape
    val handleBottom = safe.getTop(density) + with(density) { 52.dp.toPx() }
    val handleCenter = (window.width + safe.getLeft(density, direction) - safe.getRight(density, direction)) / 2f
    val handleHalfWidth = with(density) { PhoneLandscapePlayerPlan.HandleTouchWidth.toPx() / 2f }
    val height = window.height.toFloat().coerceAtLeast(1f)
    val width = window.width.toFloat()
    val mask = remember { Path() }

    Box(Modifier.fillMaxSize().then(if (expanded) Modifier.semantics { paneTitle = "正在播放" }
        else Modifier.clearAndSetSemantics {}).playerVerticalDrag(expanded, acceptDown = {
            val pose = if (reduced) PlayerZoomPose() else motion.geometry.pose
            val scale = pose.scale.coerceAtLeast(.01f)
            val x = (it.x - width / 2 - pose.x * width) / scale + width / 2
            val y = (it.y - height / 2 - pose.y.coerceAtLeast(0f) * height) / scale + height / 2
            val maskTop = (1f - pose.maskHeight.coerceIn(0f, 1f)) * height / 2
            y in maskTop..handleBottom && (!landscape || abs(x - handleCenter) <= handleHalfWidth)
        }, direction = 1,
            onDrag = { motion.drag(it, height, density.density, reduced) },
            onEnd = { distance, velocity ->
                val dismissing = shouldDismissPlayer(distance, velocity, density.density)
                motion.release(distance, velocity, height, density.density, dismissing)
                if (dismissing) dismiss()
            },
            onCancel = { motion.release(0f, 0f, height, density.density, false) },
            coordinateSpace = window,
        )) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = motion.opacity
            if (!reduced) {
                val pose = motion.geometry.pose
                val scale = pose.scale.coerceAtLeast(.01f)
                scaleX = scale
                scaleY = scale
                translationX = pose.x * size.width
                // A returning spring can overshoot upwards. Keep the bottom
                // edge covered while the last few millimeters settle.
                translationY = pose.y.coerceAtLeast(0f) * size.height
            }
        }.drawWithCache {
            onDrawWithContent {
                val geometry = motion.geometry
                if (reduced || (geometry.pose.maskHeight >= 1f && geometry.radius <= 0f)) {
                    drawContent()
                } else {
                    val heightToDraw = size.height * geometry.pose.maskHeight.coerceIn(0f, 1f)
                    val inset = (size.height - heightToDraw) / 2
                    val radius = geometry.radius.coerceIn(0f, heightToDraw / 2)
                    mask.rewind()
                    if (source?.cornerRadius != null) {
                        val outline = ContinuousArtworkShape(radius.toDp(), usesFullRadius = true)
                            .createOutline(Size(size.width, heightToDraw), layoutDirection, this)
                        mask.addPath(outline.path, Offset(0f, inset))
                    } else {
                        mask.addRoundRect(RoundRect(Rect(0f, inset, size.width, size.height - inset),
                            CornerRadius(radius)))
                    }
                    clipPath(mask) { this@onDrawWithContent.drawContent() }
                }
            }
        }) {
            // Retain the player's display list while the outer layer updates
            // its mask. The viewport also survives an interrupted dismissal.
            PlayerScreen(model, expanded, freezeRenderer, dismiss, onNeteaseLogin, openCollection,
                modifier = Modifier.graphicsLayer(), foregroundOpacity = foregroundOpacity)
        }
        if (!expanded) {
            Box(Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            })
        }
    }
    if (!expanded && source != null && model.current != null) {
        // While the outgoing surface still covers the dock, let a tap on the
        // dock's track summary reverse it. This target vanishes with the fade.
        val bounds = source.bounds
        Box(Modifier.layout { measurable, constraints ->
            val width = (bounds.width / 2f).roundToInt()
            val left = if (layoutDirection == LayoutDirection.Ltr) bounds.left.roundToInt() else bounds.right.roundToInt() - width
            val top = bounds.top.roundToInt()
            val placeable = measurable.measure(Constraints.fixed(width, bounds.height.roundToInt()))
            layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(left, top) }
        }.openPlayerOnSwipe(true, reopen).clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button,
            onClickLabel = "打开正在播放", onClick = reopen))
    }
}

@Composable
private fun rememberPlayerReduceMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    var reduced by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = !ValueAnimator.areAnimatorsEnabled()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}
