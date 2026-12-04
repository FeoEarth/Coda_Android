package org.feoearth.coda

import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs

internal data class PlayerDockAnchor(val bounds: Rect, val cornerRadius: Dp?, val windowSize: IntSize) {
    fun isIn(window: IntSize) = windowSize == window &&
        bounds.width > 0f && bounds.height > 0f && bounds.left >= 0f && bounds.top >= 0f &&
        bounds.right <= window.width + 1f && bounds.bottom <= window.height + 1f
}

// Values are normalized to the window so resize/rotation can retarget an in-flight spring.
internal data class PlayerZoomPose(
    val x: Float = 0f, val y: Float = 0f, val scale: Float = 1f, val maskHeight: Float = 1f,
) {
    // Lyrics and controls belong to the full player. Fade them before the
    // mask becomes a strip, while the opaque surface can still follow the drag.
    val foregroundOpacity: Float
        get() {
            val fraction = ((maskHeight - .64f) / .34f).coerceIn(0f, 1f)
            return fraction * fraction * (3f - 2f * fraction)
        }

    val nearFullScreen: Boolean
        get() = maskHeight >= .97f && abs(y) <= .04f && abs(x) <= .025f && scale >= .98f

    companion object {
        val Vector = TwoWayConverter<PlayerZoomPose, AnimationVector4D>(
            { AnimationVector4D(it.x, it.y, it.scale, it.maskHeight) },
            { PlayerZoomPose(it.v1, it.v2, it.v3, it.v4) },
        )
        val ZeroVelocity = AnimationVector4D(0f, 0f, 0f, 0f)
        val VisibilityThreshold = PlayerZoomPose(.0005f, .0005f, .0005f, .001f)
    }
}

internal data class PlayerZoomGeometry(
    val pose: PlayerZoomPose = PlayerZoomPose(), val radius: Float = 0f,
) {
    fun canHandOffTo(dock: PlayerZoomGeometry?, window: IntSize): Boolean {
        if (dock == null) return pose.y >= .75f
        if (window.height <= 0) return false
        val target = dock.pose
        val dockHeight = target.scale * target.maskHeight
        // Compare the actual visible edges in window-height units. Looking
        // only at the center allows a tall crop to fade over the browse page.
        val vertical = abs(pose.y - target.y) + abs(pose.scale * pose.maskHeight - dockHeight) / 2f
        val horizontal = (abs(pose.x - target.x) + abs(pose.scale - target.scale) / 2f) * window.width / window.height
        return maxOf(vertical, horizontal) <= dockHeight * .60f
    }

    companion object {
        fun collapsed(bounds: Rect?, window: IntSize, dockRadius: Float?): PlayerZoomGeometry {
            if (bounds == null) return PlayerZoomGeometry(PlayerZoomPose(y = 1f))
            val scale = bounds.width / window.width
            return PlayerZoomGeometry(
                PlayerZoomPose(
                    bounds.center.x / window.width - .5f, bounds.center.y / window.height - .5f,
                    scale, (bounds.height / scale / window.height).coerceAtMost(1f),
                ),
                (dockRadius ?: bounds.height / 2f) / scale,
            )
        }
    }
}

internal enum class PlayerZoomSpring(response: Float, val damping: Float) {
    Open(.5f, .94f), Dismiss(.42f, 1f), Cancel(.38f, .86f);

    val stiffness = (2f * PI.toFloat() / response).let { it * it }
}

internal fun shouldDismissPlayer(distance: Float, velocity: Float, density: Float) =
    distance > 0f && (distance > 110f * density || distance + velocity * .25f > 190f * density)

internal fun playerDragGeometry(base: PlayerZoomGeometry, distance: Float, height: Float, density: Float): PlayerZoomGeometry {
    val pull = distance.coerceAtLeast(0f)
    val scale = base.pose.scale * (1f - .14f * (pull / height).coerceAtMost(1f))
    val corner = (36f * density * (pull / (40f * density)).coerceAtMost(1f)) / scale
    return PlayerZoomGeometry(base.pose.copy(y = base.pose.y + pull / height, scale = scale), maxOf(base.radius, corner))
}

// The pose and opacity are read from drawing/layer scopes. Only gesture boundaries
// and visibility changes invalidate composition.
@Stable
internal class PlayerZoomMotion(initiallyExpanded: Boolean) {
    var geometry by mutableStateOf(if (initiallyExpanded) PlayerZoomGeometry() else PlayerZoomGeometry(PlayerZoomPose(y = 1f)))
        private set
    var opacity by mutableFloatStateOf(if (initiallyExpanded) 1f else 0f)
        private set
    var visible by mutableStateOf(initiallyExpanded)
        private set
    var moving by mutableStateOf(false)
        private set
    var epoch by mutableIntStateOf(0)
        private set

    private var dragBase: PlayerZoomGeometry? = null
    private var dragOpacity = 1f
    private var poseVelocity = PlayerZoomPose.ZeroVelocity
    private var radiusVelocity = 0f
    private var returningFromDrag = false
    private var settledClosed = !initiallyExpanded

    fun drag(distance: Float, height: Float, density: Float, reduced: Boolean) {
        val base = dragBase ?: geometry.also {
            dragBase = it
            dragOpacity = opacity
            epoch++
            moving = true
        }
        if (reduced) {
            opacity = dragOpacity * (1f - (distance / height).coerceIn(0f, 1f))
        } else geometry = playerDragGeometry(base, distance, height, density)
    }

    fun release(distance: Float, velocity: Float, height: Float, density: Float, dismiss: Boolean) {
        val base = dragBase ?: return
        dragBase = null
        returningFromDrag = !dismiss
        val speed = if (distance > 0f || velocity > 0f) velocity else 0f
        // Differentiate the visible drag pose in the same coordinates as the spring.
        val before = playerDragGeometry(base, distance, height, density)
        val next = playerDragGeometry(base, distance + if (speed < 0f) -1f else 1f, height, density)
        val dt = abs(speed)
        poseVelocity = AnimationVector4D(0f, (next.pose.y - before.pose.y) * dt,
            (next.pose.scale - before.pose.scale) * dt, 0f)
        radiusVelocity = (next.radius - before.radius) * dt
        epoch++
    }

    suspend fun animateGeometry(expanded: Boolean, collapsed: PlayerZoomGeometry, reduced: Boolean, epochAtStart: Int) {
        if (dragBase != null && expanded) return
        if (!expanded && dragBase != null) {
            dragBase = null
            poseVelocity = PlayerZoomPose.ZeroVelocity
            radiusVelocity = 0f
        }
        val target = if (expanded || reduced) PlayerZoomGeometry() else collapsed
        if (settledClosed) {
            // A new presentation starts at the latest measured dock.
            geometry = if (reduced) PlayerZoomGeometry() else collapsed
            poseVelocity = PlayerZoomPose.ZeroVelocity
            radiusVelocity = 0f
            settledClosed = !expanded
        }
        if (reduced || (!expanded && !visible)) {
            geometry = target
            moving = false
            return
        }
        val spec = when {
            !expanded -> PlayerZoomSpring.Dismiss
            returningFromDrag -> PlayerZoomSpring.Cancel
            else -> PlayerZoomSpring.Open
        }
        if (geometry == target && poseVelocity == PlayerZoomPose.ZeroVelocity && radiusVelocity == 0f) {
            moving = false
            return
        }
        val pose = TargetBasedAnimation(spring(spec.damping, spec.stiffness, PlayerZoomPose.VisibilityThreshold),
            PlayerZoomPose.Vector, geometry.pose, target.pose, poseVelocity)
        val corner = TargetBasedAnimation(spring(spec.damping, spec.stiffness, .25f),
            Float.VectorConverter, geometry.radius, target.radius, Float.VectorConverter.convertToVector(radiusVelocity))
        moving = true
        val start = withFrameNanos { it }
        do {
            val elapsed = withFrameNanos { it } - start
            if (epoch != epochAtStart || (!expanded && !visible)) break
            geometry = PlayerZoomGeometry(pose.getValueFromNanos(elapsed), corner.getValueFromNanos(elapsed))
            poseVelocity = pose.getVelocityVectorFromNanos(elapsed)
            radiusVelocity = corner.getVelocityVectorFromNanos(elapsed).value
        } while (!pose.isFinishedFromNanos(elapsed) || !corner.isFinishedFromNanos(elapsed))
        if (epoch == epochAtStart) {
            if (expanded) returningFromDrag = false
            moving = false
        }
    }

    suspend fun animateOpacity(expanded: Boolean, reduced: Boolean, epochAtStart: Int, readyToHandOff: () -> Boolean) {
        if (reduced && dragBase != null && expanded) return
        if (expanded) visible = true
        val target = if (expanded) 1f else 0f
        if (opacity != target) {
            if (!expanded && !reduced) {
                // Retargeting the geometry can change when the handoff begins.
                // Once the fade begins, it runs independently to completion.
                snapshotFlow(readyToHandOff).first { it }
            }
            val easing = when {
                reduced -> FastOutSlowInEasing
                expanded -> CubicBezierEasing(0f, 0f, .58f, 1f)
                else -> CubicBezierEasing(.42f, 0f, 1f, 1f)
            }
            val duration = if (expanded || reduced) 200 else 100
            val fade = TargetBasedAnimation(tween(duration, easing = easing), Float.VectorConverter, opacity, target)
            val start = withFrameNanos { it }
            do {
                val elapsed = withFrameNanos { it } - start
                if (reduced && epoch != epochAtStart) return
                opacity = fade.getValueFromNanos(elapsed)
            } while (!fade.isFinishedFromNanos(elapsed))
        }
        if (!expanded) {
            visible = false
            settledClosed = true
            returningFromDrag = false
        }
    }
}
