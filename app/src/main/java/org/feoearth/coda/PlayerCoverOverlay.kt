package org.feoearth.coda

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest

internal enum class CoverSlot { Mini, Large, Panel }

internal data class CoverPose(val bounds: Rect, val radius: Float, val shadow: Float = 0f) {
    fun blend(other: CoverPose, fraction: Float): CoverPose = CoverPose(
        lerp(bounds, other.bounds, fraction),
        radius + (other.radius - radius) * fraction,
        shadow + (other.shadow - shadow) * fraction,
    )
}

/** The panel transition lives inside the full-player endpoint of the gesture transition. */
internal fun playerCoverPose(
    mini: CoverPose?, large: CoverPose?, panel: CoverPose?,
    open: Float, panelProgress: Float, sink: Float,
): CoverPose? {
    val full = if (large != null && panel != null) large.blend(panel, panelProgress.coerceIn(0f, 1f))
        else large ?: panel
    val pose = if (mini != null && full != null) mini.blend(full, open.coerceIn(0f, 1f)) else mini ?: full
    return pose?.let { it.copy(bounds = it.bounds.translate(0f, sink)) }
}

internal class PlayerCoverAnchors {
    var panel by mutableStateOf(false)
    var dockViewport: LayoutCoordinates? = null
    var fullViewport: LayoutCoordinates? = null
    // Each slot retains its last fixed layout even when its AnimatedContent leaves.
    // The whole registry belongs to one window layout, so a resize cannot reuse it.
    private val anchors = mutableStateMapOf<CoverSlot, CoverPose>()

    fun place(slot: CoverSlot, item: LayoutCoordinates, radius: Float, shadow: Float) {
        val viewport = if (slot == CoverSlot.Mini) dockViewport else fullViewport
        if (viewport?.isAttached != true || !item.isAttached || item.size.width <= 0 || item.size.height <= 0) return
        val point = viewport.localPositionOf(item, Offset.Zero)
        if (!point.x.isFinite() || !point.y.isFinite()) return
        anchors[slot] = CoverPose(Rect(point.x, point.y, point.x + item.size.width, point.y + item.size.height), radius, shadow)
    }

    fun pose(dockOrigin: Offset?, open: Float, panelProgress: Float, sink: Float): CoverPose? {
        val mini = dockOrigin?.let { origin -> anchors[CoverSlot.Mini]?.let { it.copy(bounds = it.bounds.translate(origin)) } }
        return playerCoverPose(mini, anchors[CoverSlot.Large], anchors[CoverSlot.Panel], open, panelProgress, sink)
    }
}

internal data class CoverEndpoint(val anchors: PlayerCoverAnchors, val slot: CoverSlot)
internal val LocalCoverEndpoint = compositionLocalOf<CoverEndpoint?> { null }

@Composable
internal fun PlayerCoverImage(
    track: Track, modifier: Modifier, radius: Dp, pixels: Int, continuous: Boolean, shadow: Dp = 0.dp,
) {
    val endpoint = LocalCoverEndpoint.current
    if (endpoint == null) {
        val shape = if (continuous) ContinuousArtworkShape(radius) else androidx.compose.foundation.shape.RoundedCornerShape(radius)
        Artwork(track, modifier.then(if (shadow > 0.dp) Modifier.shadow(shadow, shape, clip = false) else Modifier),
            radius, pixels, continuous = continuous)
    } else {
        val density = LocalDensity.current
        Box(modifier.onGloballyPositioned {
            with(density) { endpoint.anchors.place(endpoint.slot, it, radius.toPx(), shadow.toPx()) }
        })
    }
}

@Composable
internal fun BoxScope.PlayerCoverOverlay(
    track: Track, anchors: PlayerCoverAnchors, modifier: Modifier = Modifier,
    open: () -> Float = { 1f }, sink: () -> Float = { 0f }, dockOrigin: (() -> Offset?)? = null,
) {
    val reduced = rememberPlayerReduceMotion()
    val panel by animateFloatAsState(if (anchors.panel) 1f else 0f,
        if (reduced) snap() else tween(300), label = "Artwork panel position")
    val context = LocalContext.current
    val request = remember(context, track.artwork) {
        track.artwork?.let { url ->
            ImageRequest.Builder(context).data(coverUrl(url, 768)).size(768).build()
        }
    }
    // The image always measures at a fixed size. Geometry and clipping are confined to this layer.
    Box(Modifier.matchParentSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        Artwork(track, Modifier.size(256.dp).then(modifier).graphicsLayer {
            val progress = open()
            val origin = dockOrigin?.invoke()
            val pose = if (dockOrigin != null && origin == null && progress <= 0f) null
                else anchors.pose(origin, progress, panel, sink())
            alpha = if (pose == null || size.width <= 0f || size.height <= 0f) 0f else 1f
            if (pose != null && size.width > 0f && size.height > 0f) {
                translationX = pose.bounds.left
                translationY = pose.bounds.top
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = pose.bounds.width / size.width
                scaleY = pose.bounds.height / size.height
                shape = ContinuousArtworkShape((pose.radius / scaleX).toDp())
                shadowElevation = pose.shadow / scaleX
                clip = true
            }
        }, radius = 0.dp, pixels = 768, imageRequest = request)
    }
}
