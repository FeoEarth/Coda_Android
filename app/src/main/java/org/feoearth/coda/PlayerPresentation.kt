package org.feoearth.coda

import android.animation.ValueAnimator
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.request.ImageRequest
import kotlin.math.abs

/** The gesture surface stays in window coordinates while its child transforms. */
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
            val firstDrag = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                val movement = change.position - down.position
                eligible = eligible && abs(movement.y) > abs(movement.x) && movement.y * direction > 0
                if (eligible) change.consume()
            } ?: return@awaitEachGesture
            tracker.addPointerInputChange(down)
            tracker.addPointerInputChange(firstDrag)
            var pointer = firstDrag.id
            var translation = firstDrag.position.y - down.position.y
            dragBy(translation)
            var completed = false
            try {
                val updateDrag: (PointerInputChange) -> Unit = { change ->
                    if (pointer != change.id) {
                        pointer = change.id
                        tracker.resetTracking()
                    }
                    translation += change.position.y - change.previousPosition.y
                    tracker.addPointerInputChange(change)
                    change.consume()
                    dragBy(translation)
                }
                val released = verticalDrag(pointer, updateDrag)
                if (released) {
                    // A brief pause before lifting cancels the fling prediction.
                    val up = currentEvent.changes.firstOrNull { it.id == pointer }
                    if (up != null) tracker.addPointerInputChange(up)
                    completed = true
                    release(translation, tracker.calculateVelocity().y)
                }
            } finally {
                if (!completed) cancel()
            }
        }
    }
}

@Composable
internal fun rememberPlayerReduceMotion(): Boolean {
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

@OptIn(ExperimentalSharedTransitionApi::class)
internal class PlayerSharedLayout(
    val scope: SharedTransitionScope, val transition: Transition<Boolean>, val motion: PlayerSharedMotion,
    val tablet: Boolean, val hasDock: Boolean, val style: PlayerMotionStyle,
) {
    var fullCoverRadius by mutableStateOf(12.dp)
    val usesSharedBounds get() = hasDock && style != PlayerMotionStyle.Desktop

    private val corner = object : CornerSize {
        override fun toPx(shapeSize: Size, density: Density): Float = with(density) {
            val open = motion.frame.open
            val closed = if (tablet) 26.dp.toPx() else motion.dock?.bounds?.height?.div(2f) ?: 26.dp.toPx()
            val rounded = closed + (36.dp.toPx() - closed) * playerBlend(open, .20f, .65f)
            rounded * (1f - playerBlend(open, .65f, 1f))
        }
    }
    val shellShape = if (tablet) ContinuousGlassShape(corner, fullRadius = true) else RoundedCornerShape(corner)
    val dockShape = if (usesSharedBounds) shellShape else if (tablet) ContinuousGlassShape(26.dp, fullRadius = true) else CircleShape

    @Composable
    fun Modifier.shell(visibility: AnimatedVisibilityScope, full: Boolean): Modifier = if (!usesSharedBounds) this else with(scope) {
        sharedBounds(rememberSharedContentState("now-playing-shell"), visibility,
            enter = EnterTransition.None, exit = ExitTransition.None,
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            boundsTransform = motion.boundsTransform, zIndexInOverlay = if (full) 2f else 1f)
    }

    fun Modifier.keepEndpointSize(): Modifier = if (!usesSharedBounds) this else with(scope) { skipToLookaheadSize() }
}

@OptIn(ExperimentalSharedTransitionApi::class)
internal class PlayerCoverTransition(val layout: PlayerSharedLayout, val visibility: AnimatedVisibilityScope, val full: Boolean)

internal val LocalPlayerCoverTransition = compositionLocalOf<PlayerCoverTransition?> { null }

/** Only the image goes into the shared overlay. Its click target and shadow stay in the endpoint. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PlayerCoverImage(
    track: Track, modifier: Modifier, radius: Dp, pixels: Int, continuous: Boolean,
    presentation: PlayerCoverTransition? = LocalPlayerCoverTransition.current,
) {
    if (presentation == null || !presentation.layout.hasDock || !presentation.layout.style.artworkMoves) {
        Artwork(track, modifier, radius, pixels, continuous = continuous)
    } else {
        val layout = presentation.layout
        val smallRadius = if (layout.tablet) 7.dp else 6.dp
        if (presentation.full) SideEffect { layout.fullCoverRadius = radius }
        val context = LocalContext.current
        val otherPixels = if (presentation.full) 128 else 768
        val request = remember(context, track.artwork, pixels, otherPixels) {
            track.artwork?.let { url ->
                ImageRequest.Builder(context)
                    .data(coverUrl(url, pixels))
                    .memoryCacheKey("player/$pixels/$url")
                    .placeholderMemoryCacheKey("player/$otherPixels/$url")
                    .build()
            }
        }
        val shared = with(layout.scope) {
            modifier.sharedElement(rememberSharedContentState("now-playing-cover:${track.id}"), presentation.visibility,
                boundsTransform = layout.motion.boundsTransform, zIndexInOverlay = 3f)
        }
        Artwork(track, shared.drawWithCache {
            val open = layout.motion.frame.open
            val corner = smallRadius + (layout.fullCoverRadius - smallRadius) * open
            val path = ContinuousArtworkShape(corner).createOutline(size, layoutDirection, this).path
            onDrawWithContent { clipPath(path) { this@onDrawWithContent.drawContent() } }
        }, 0.dp, pixels, imageRequest = request)
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PlayerPresentation(
    model: CodaModel, expanded: Boolean, shared: PlayerSharedLayout, landing: Float, reduced: Boolean,
    onNeteaseLogin: () -> Unit, openCollection: (CatalogEntry) -> Unit, reopen: () -> Unit, close: () -> Unit,
) {
    val motion = shared.motion
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val anchor = motion.dock?.takeIf { shared.hasDock && it.fits(window) }
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val layout = with(density) {
        NowPlayingLayout.forWindow(
            (window.width - safe.getLeft(density, direction) - safe.getRight(density, direction)).coerceAtLeast(0).toDp(),
            (window.height - safe.getTop(density) - safe.getBottom(density)).coerceAtLeast(0).toDp(), tablet,
        )
    }
    val handleBottom = safe.getTop(density) + with(density) { 52.dp.toPx() }
    val handleCenter = (window.width + safe.getLeft(density, direction) - safe.getRight(density, direction)) / 2f
    val handleHalfWidth = with(density) { PhoneLandscapePlayerPlan.HandleTouchWidth.toPx() / 2f }
    val onReopen by rememberUpdatedState(reopen)
    val reopenBounds by rememberUpdatedState(anchor?.bounds)
    val desktop = shared.style == PlayerMotionStyle.Desktop
    val windowSize = Size(window.width.toFloat(), window.height.toFloat())
    val windowCenter = Offset(windowSize.width / 2f, windowSize.height / 2f)
    val fallbackTravel = windowSize.height * if (desktop) 1f else .55f

    shared.transition.AnimatedVisibility(visible = { it }, enter = EnterTransition.None, exit = ExitTransition.None,
        modifier = Modifier.fillMaxSize().zIndex(1f)) {
        val visibility = this
        val controlsEnabled = expanded && !motion.moving
        Box(Modifier.fillMaxSize()
            .then(if (controlsEnabled) Modifier.semantics { paneTitle = "正在播放" } else Modifier.clearAndSetSemantics {})
            .playerVerticalDrag(expanded, acceptDown = { position ->
                val open = motion.frame.open
                val bounds = anchor?.bounds
                val point = when {
                    bounds != null && !shared.style.artworkMoves -> {
                        val pose = playerZoomPose(open, windowSize, bounds)
                        (position - pose.offset - windowCenter * (1f - pose.scale)) / pose.scale
                    }
                    bounds != null -> position - bounds.topLeft * (1f - open) - Offset(0f, motion.frame.sink)
                    !shared.usesSharedBounds && !reduced -> position - Offset(0f, fallbackTravel * (1f - open))
                    else -> position
                }
                open >= .67f && point.y in 0f..handleBottom && point.x in 0f..windowSize.width &&
                    (layout != NowPlayingLayout.Landscape || abs(point.x - handleCenter) <= handleHalfWidth)
            }, direction = 1,
                onDrag = {
                    val travel = if (desktop) anchor?.bounds?.center?.y?.minus(window.height / 2f) else anchor?.bounds?.top
                    motion.pull(it, travel?.takeIf { it > 0f } ?: fallbackTravel)
                },
                onEnd = { distance, speed ->
                    val dismiss = if (desktop) desktopPlayerDismisses(distance, speed, density.density, window.height.toFloat())
                    else playerDismisses(distance, speed, density.density)
                    motion.release(!dismiss, speed, reduced, landing)
                    if (dismiss) close()
                },
                onCancel = motion::cancelPull,
                coordinateSpace = window to shared.style,
            )) {
            val shell = with(shared) { Modifier.fillMaxSize().shell(visibility, full = true) }
            val surface = when {
                desktop -> shell.desktopPlayerZoom(motion, anchor?.bounds, reduced, shared.tablet)
                shared.usesSharedBounds -> shell.clip(shared.shellShape)
                !reduced -> shell.graphicsLayer { translationY = fallbackTravel * (1f - motion.frame.open) }
                else -> shell
            }
            val viewport = with(shared) { Modifier.keepEndpointSize() }.then(
                if (!desktop && !shared.style.artworkMoves && anchor != null) Modifier.graphicsLayer {
                    // Put one fixed-size viewport inside the moving shell, including both columns.
                    val pose = playerZoomPose(motion.frame.open, size, anchor.bounds)
                    scaleX = pose.scale
                    scaleY = pose.scale
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationY = (pose.maskHeight - size.height) * pose.scale / 2f
                } else Modifier)
            val backgroundAlpha = remember(shared) {
                { if (shared.hasDock) playerBlend(motion.frame.open, .13f, .71f) else motion.frame.open }
            }
            val foregroundAlpha = remember(shared) {
                { if (shared.hasDock) playerBlend(motion.frame.open, if (shared.style.artworkMoves) .48f else .56f, .95f)
                    else motion.frame.open }
            }
            CompositionLocalProvider(LocalPlayerCoverTransition provides PlayerCoverTransition(shared, visibility, full = true)) {
                PlayerScreen(model, controlsEnabled, motion.moving, close, onNeteaseLogin, openCollection,
                    modifier = surface,
                    viewport = viewport, backgroundOpacity = backgroundAlpha, foregroundOpacity = foregroundAlpha)
            }
            if (!controlsEnabled) {
                Box(Modifier.matchParentSize().pointerInput(expanded) {
                    if (expanded) awaitPointerEventScope { while (true) awaitPointerEvent() }
                    else detectTapGestures { point ->
                        if (reopenBounds?.contains(point) == true && motion.dockSummary?.contains(point) == true) onReopen()
                    }
                })
            }
        }
    }
}

private fun Modifier.desktopPlayerZoom(motion: PlayerSharedMotion, anchor: Rect?, reduced: Boolean, tablet: Boolean): Modifier {
    if (reduced) return this
    return graphicsLayer {
        val pose = playerZoomPose(motion.frame.open, size, anchor)
        translationX = pose.offset.x
        translationY = pose.offset.y
        scaleX = pose.scale
        scaleY = pose.scale
    }.drawWithCache {
        val mask = Path()
        onDrawWithContent {
            val open = motion.frame.open
            if (anchor == null || open >= 1f) drawContent() else {
                val pose = playerZoomPose(open, size, anchor)
                val inset = (size.height - pose.maskHeight) / 2f
                val radius = (if (tablet) 26.dp.toPx() else anchor.height / 2f) * (1f - open) / pose.scale
                mask.rewind()
                mask.addContinuousRoundRect(Rect(0f, inset, size.width, size.height - inset), radius, usesFullRadius = true)
                clipPath(mask) { this@onDrawWithContent.drawContent() }
            }
        }
    }
}
