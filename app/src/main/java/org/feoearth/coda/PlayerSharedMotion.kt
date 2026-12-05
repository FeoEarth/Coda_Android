package org.feoearth.coda

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

internal data class PlayerDockAnchor(val bounds: Rect, val windowSize: IntSize) {
    fun fits(window: IntSize) = windowSize == window && bounds.width > 0f && bounds.height > 0f &&
        bounds.left >= -1f && bounds.top >= 0f && bounds.right <= window.width + 1f && bounds.bottom <= window.height + 1f
}

internal const val PlayerSharedDuration = 460
private const val LandingStart = .62f

internal enum class PlayerMotionStyle {
    PhonePortrait, PhoneLandscape, Pad, Desktop;

    val artworkMoves get() = this == PhonePortrait

    companion object {
        fun forWindow(layout: NowPlayingLayout, width: Dp, height: Dp, desktopWindow: Boolean): PlayerMotionStyle = when {
            desktopWindow || (width >= 1280.dp && width > height) -> Desktop
            layout == NowPlayingLayout.TabletPortrait || layout == NowPlayingLayout.TabletLandscape -> Pad
            layout == NowPlayingLayout.Landscape || width > height -> PhoneLandscape
            else -> PhonePortrait
        }
    }
}

internal data class PlayerZoomPose(val offset: Offset, val scale: Float, val maskHeight: Float)

internal fun playerZoomPose(open: Float, size: Size, dock: Rect?): PlayerZoomPose {
    if (dock == null) return PlayerZoomPose(Offset(0f, size.height * (1f - open)), 1f, size.height)
    val fromScale = (dock.width / size.width.coerceAtLeast(1f)).coerceIn(.05f, 1f)
    val scale = fromScale + (1f - fromScale) * open
    val offset = (dock.center - Offset(size.width / 2, size.height / 2)) * (1f - open)
    val visibleHeight = dock.height + (size.height - dock.height) * open
    return PlayerZoomPose(offset, scale, visibleHeight / scale)
}

internal fun playerBlend(value: Float, start: Float, end: Float): Float {
    val progress = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return progress * progress * (3f - 2f * progress)
}

internal data class PlayerSharedFrame(val open: Float, val sink: Float = 0f)

/** A single physical clock drives the seek fraction and the translation-only landing. */
internal class PlayerSettle(
    private val start: PlayerSharedFrame, open: Boolean, velocity: Float, private val landing: Float,
    style: PlayerMotionStyle = PlayerMotionStyle.PhonePortrait, returningFromPull: Boolean = false,
) {
    private val end = if (open) 1f else 0f
    private val delta = end - start.open
    private val stiffness = when {
        style == PlayerMotionStyle.Desktop -> if (open) 220f else 280f
        returningFromPull -> 273f // CoverZoomMotion: response 0.38 s.
        style == PlayerMotionStyle.PhonePortrait -> if (open) 255f else 208f
        else -> if (open) 158f else 224f // CoverZoomMotion: response 0.50 / 0.42 s.
    }
    private val damping = when {
        style == PlayerMotionStyle.Desktop -> if (open) .9f else .92f
        returningFromPull -> .86f
        else -> 1f
    }
    // A released pull retains its momentum. Tapping to reopen an outgoing player reverses immediately.
    private val maxSpeed = 8f * abs(delta)
    private val speed = if (returningFromPull || velocity * delta > 0f) velocity.coerceIn(-maxSpeed, maxSpeed) else 0f
    private val spring = TargetBasedAnimation(
        spring(dampingRatio = damping, stiffness = stiffness, visibilityThreshold = .001f),
        Float.VectorConverter, start.open, end, AnimationVector1D(speed),
    )
    val durationNanos = maxOf(spring.durationNanos, if (landing > 0f || start.sink > 0f) 260_000_000L else 1L)

    fun frame(elapsed: Long): PlayerSharedFrame {
        if (elapsed <= 0L) return start
        if (elapsed >= durationNanos) return PlayerSharedFrame(end)
        val time = elapsed.toFloat() / durationNanos
        val window = ((time - LandingStart) / (1f - LandingStart)).coerceIn(0f, 1f)
        val dip = sin(PI * window).toFloat()
        val sink = start.sink * (1f - playerBlend(time, 0f, LandingStart)) + landing * dip * dip
        val progress = spring.getValueFromNanos(elapsed).coerceIn(.0001f, .9999f)
        return PlayerSharedFrame(progress, sink)
    }

    fun velocity(elapsed: Long) = spring.getVelocityVectorFromNanos(elapsed).value
}

internal fun playerDismisses(distance: Float, velocity: Float, density: Float) =
    distance > 0f && (distance > 110f * density || distance + velocity * .25f > 190f * density)

internal fun desktopPlayerDismisses(distance: Float, velocity: Float, density: Float, height: Float) =
    distance > minOf(160f * density, height * .22f) ||
        (distance > 24f * density && distance + velocity * .25f > height * .4f)

internal fun playerSeekFraction(fromOpen: Boolean, open: Float) =
    if (fromOpen) 1f - open.coerceIn(0f, 1f) else open.coerceIn(0f, 1f)

@Stable
internal class PlayerSharedMotion(private val scope: CoroutineScope, initiallyOpen: Boolean) {
    val state = SeekableTransitionState(initiallyOpen)
    var moving by mutableStateOf(false)
        private set
    var frame by mutableStateOf(PlayerSharedFrame(if (initiallyOpen) 1f else 0f))
        private set
    var dock by mutableStateOf<PlayerDockAnchor?>(null)
    var dockSummary: Rect? = null
    var style by mutableStateOf(PlayerMotionStyle.PhonePortrait)

    private var targetOpen = initiallyOpen
    private var reduced = false
    private var job: Job? = null
    private var drag: Drag? = null
    private var velocity = 0f

    private class Drag(val start: PlayerSharedFrame, val travel: Float) {
        val updates = Channel<Float>(Channel.CONFLATED)
    }

    fun request(open: Boolean, reduceMotion: Boolean, landing: Float) {
        if (open == targetOpen && reduceMotion == reduced) return
        settle(open, reduceMotion, landing, velocity)
    }

    fun pull(distance: Float, travel: Float) {
        if (reduced) return
        val current = drag ?: Drag(frame, travel.coerceAtLeast(1f)).also { gesture ->
            job?.cancel()
            drag = gesture
            moving = true
            velocity = 0f
            job = scope.launch {
                prepare()
                for (translation in gesture.updates) {
                    val open = (gesture.start.open - translation / gesture.travel).coerceIn(.001f, 1f)
                    val sink = gesture.start.sink * (1f - playerBlend(abs(translation), 0f, gesture.travel * .1f))
                    seek(PlayerSharedFrame(open, sink))
                }
            }
        }
        current.updates.trySend(distance)
    }

    fun release(open: Boolean, speed: Float, reduceMotion: Boolean, landing: Float) {
        val gesture = drag
        settle(open, reduceMotion, landing, if (gesture == null) 0f else -speed / gesture.travel,
            returningFromPull = open && gesture != null)
    }

    fun cancelPull() {
        if (drag != null) settle(open = true, reduceMotion = reduced, landing = 0f, speed = 0f, returningFromPull = true)
    }

    private fun settle(open: Boolean, reduceMotion: Boolean, landing: Float, speed: Float, returningFromPull: Boolean = false) {
        drag?.updates?.cancel()
        drag = null
        job?.cancel()
        targetOpen = open
        reduced = reduceMotion
        moving = true
        job = scope.launch {
            if (!reduceMotion) {
                prepare()
                val dip = if (open || !style.artworkMoves) 0f else landing
                val animation = PlayerSettle(frame, open, speed, dip, style, returningFromPull)
                val started = withFrameNanos { it }
                var elapsed: Long
                do {
                    elapsed = withFrameNanos { it } - started
                    seek(animation.frame(elapsed))
                    velocity = animation.velocity(elapsed)
                } while (elapsed < animation.durationNanos)
            }
            state.snapTo(open)
            frame = PlayerSharedFrame(if (open) 1f else 0f)
            velocity = 0f
            moving = false
        }
    }

    private suspend fun prepare() {
        if (state.currentState == state.targetState) {
            state.seekTo(0f, targetState = !state.currentState)
        }
    }

    private suspend fun seek(next: PlayerSharedFrame) {
        // Keep the original endpoints until the gesture or spring reaches one of them.
        // Changing targetState in flight makes Compose rebase the outgoing animation.
        frame = next
        state.seekTo(playerSeekFraction(state.currentState, next.open))
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    val boundsTransform = BoundsTransform { _, _ ->
        PlayerSharedBoundsSpec { if (style.artworkMoves) frame.sink else 0f }
    }
}

/** The shell and artwork are separate overlay nodes, so both must translate their bounds. */
private class PlayerSharedBoundsSpec(private val sink: () -> Float) : FiniteAnimationSpec<Rect> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<Rect, V>): VectorizedFiniteAnimationSpec<V> {
        val linear = tween<Rect>(PlayerSharedDuration, easing = LinearEasing).vectorize(converter)
        return object : VectorizedFiniteAnimationSpec<V> by linear {
            override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V {
                val value = linear.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
                val offset = sink()
                return if (offset == 0f) value else converter.convertToVector(converter.convertFromVector(value).translate(0f, offset))
            }
        }
    }
}
