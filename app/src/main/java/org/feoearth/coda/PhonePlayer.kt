package org.feoearth.coda

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import kotlin.math.abs

@Composable
internal fun PhoneDock(
    model: CodaModel, haze: HazeState, insets: WindowInsets, selected: PhoneTab,
    onTab: (PhoneTab) -> Unit, onDragTab: (PhoneTab) -> Unit,
    openPlayer: () -> Unit, onPlayerBounds: (PlayerDockAnchor) -> Unit, dockOpacity: () -> Float,
) {
    val track = model.current
    Box(Modifier.fillMaxWidth().windowInsetsPadding(insets).padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FloatingChromeSurface(haze, Modifier.reportPlayerBounds(onPlayerBounds).graphicsLayer { alpha = dockOpacity() }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).openPlayerOnSwipe(track != null, openPlayer)
                    .padding(start = 8.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DockTrackSummary(track, model.playingPreview, openPlayer, Modifier.weight(1f), capsule = true)
                    DockTransport(model, track != null)
                }
            }
            FloatingChromeSurface(haze) { DockTabs(selected, onTab, onDragTab) }
        }
    }
}

@Composable
internal fun TabletPlayerDock(
    model: CodaModel, haze: HazeState, insets: WindowInsets, layout: TabletBrowseLayout,
    openPlayer: () -> Unit, onPlayerBounds: (PlayerDockAnchor) -> Unit, dockOpacity: () -> Float,
) {
    val track = model.current
    val tint = MaterialTheme.colorScheme.onSurface
    val favorite = track != null && model.favorites.any { it.id == track.id }
    Box(Modifier.fillMaxWidth().windowInsetsPadding(insets)
        .padding(start = layout.detailStart + TabletDockInset, end = TabletDockInset, bottom = 10.dp)) {
        val dockRadius = 26.dp
        val shape = ContinuousArtworkShape(dockRadius, usesFullRadius = true)
        FloatingChromeSurface(haze, Modifier.reportPlayerBounds(onPlayerBounds, dockRadius)
            .graphicsLayer { alpha = dockOpacity() }, shape = shape) {
            Row(Modifier.fillMaxWidth().height(64.dp).clip(shape).openPlayerOnSwipe(track != null, openPlayer)
                .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                val summaryWidth = if (layout.showsDockProgress) Modifier.width(180.dp) else Modifier.weight(1f)
                DockTrackSummary(track, model.playingPreview, openPlayer, summaryWidth)
                if (layout.showsDockProgress) {
                    PlaybackProgress(model, Modifier.weight(1f).padding(horizontal = 16.dp), tint = tint)
                }
                IconButton(onClick = { track?.let(model::favorite) }, enabled = track != null, modifier = Modifier.size(44.dp)) {
                    Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        if (favorite) "取消收藏" else "收藏", Modifier.size(22.dp),
                        tint = if (favorite) CodaRed else tint.copy(alpha = if (track == null) .4f else 1f))
                }
                DockTransport(model, track != null, buttonSize = 44.dp, showBuffering = true)
                AudioOutputButton(iconOnly = true, enabled = track != null)
                if (track != null) PlayerTrackMenu(model, track, tint = tint)
                else IconButton(onClick = {}, enabled = false, modifier = Modifier.size(44.dp)) {
                    Icon(PlayerIcons.More, "更多播放操作", Modifier.size(21.dp), tint = tint.copy(alpha = .4f))
                }
            }
        }
    }
}

@Composable
private fun DockTrackSummary(track: Track?, preview: Boolean, openPlayer: () -> Unit, modifier: Modifier, capsule: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val radius = if (capsule) 6.dp else 7.dp
    val shape = if (capsule) ContinuousArtworkShape(radius) else RoundedCornerShape(radius)
    val artwork = Modifier.size(40.dp).then(if (capsule) Modifier.shadow(
        4.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = .15f), spotColor = Color.Black.copy(alpha = .15f),
    ) else Modifier)
    Row(modifier.clickable(enabled = track != null, onClickLabel = "打开正在播放", onClick = openPlayer)
        .padding(start = if (capsule) 4.dp else 0.dp)
        .padding(vertical = if (capsule) 6.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (track != null) Artwork(track, artwork, radius, 128, continuous = capsule)
        else Box(artwork.background(colors.surfaceVariant, shape),
            contentAlignment = Alignment.Center) {
            Icon(PlayerIcons.Note, null, Modifier.size(22.dp), tint = colors.onSurfaceVariant.copy(alpha = .45f))
        }
        Column(Modifier.padding(start = 10.dp, end = 4.dp)) {
            Text(track?.title ?: "未在播放", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (preview) "试听片段" else track?.artist?.ifBlank { "Coda" } ?: "Coda",
                fontSize = 12.sp, lineHeight = 15.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DockTransport(model: CodaModel, enabled: Boolean, buttonSize: Dp = 42.dp, showBuffering: Boolean = false) {
    val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .65f)
    DockControl(PlayerIcons.Previous, "上一首", enabled, buttonSize, model::previous)
    IconButton(onClick = model::togglePlay, enabled = enabled, modifier = Modifier.size(buttonSize)) {
        if (enabled && showBuffering && model.buffering) {
            CircularProgressIndicator(Modifier.size(20.dp), color = tint, strokeWidth = 2.dp)
        } else PlaybackGlyph(model.playing, 23, tint)
    }
    DockControl(PlayerIcons.Next, "下一首", enabled, buttonSize, model::next)
}

@Composable
private fun Modifier.reportPlayerBounds(report: (PlayerDockAnchor) -> Unit, cornerRadius: Dp? = null): Modifier {
    val window = LocalWindowInfo.current
    return onGloballyPositioned { report(PlayerDockAnchor(Rect(it.positionInRoot(), it.size.toSize()), cornerRadius, window.containerSize)) }
}

@Composable
internal fun Modifier.openPlayerOnSwipe(enabled: Boolean, openPlayer: () -> Unit): Modifier {
    val density = LocalDensity.current
    val travel = with(density) { 28.dp.toPx() }
    val prediction = with(density) { 72.dp.toPx() }
    return playerVerticalDrag(enabled, direction = -1, onEnd = { distance, velocity ->
        if (distance < 0 && (distance < -travel || distance + velocity * .25f < -prediction)) openPlayer()
    })
}

@Composable
private fun DockTabs(selected: PhoneTab, onTab: (PhoneTab) -> Unit, onDragTab: (PhoneTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val changeTab by rememberUpdatedState(onTab)
    val dragToTab by rememberUpdatedState(onDragTab)
    val activeTab by rememberUpdatedState(selected)
    val direction = LocalLayoutDirection.current
    val sign = if (direction == LayoutDirection.Ltr) 1f else -1f
    val position = remember { Animatable(selected.ordinal.toFloat(), visibilityThreshold = .001f) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var releaseFraction by remember { mutableStateOf<Float?>(null) }
    var gestureEnd by remember { mutableIntStateOf(0) }
    val dragging by remember { derivedStateOf { dragFraction != null } }

    LaunchedEffect(selected, dragging, gestureEnd) {
        if (!dragging) {
            releaseFraction?.let { position.snapTo(capsulePosition(it)) }
            releaseFraction = null
            position.animateTo(selected.ordinal.toFloat(), spring(.82f, 322f))
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp).pointerInput(direction) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val drag = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                ?: return@awaitEachGesture
            val movement = drag.position - down.position
            if (abs(movement.x) <= abs(movement.y)) return@awaitEachGesture
            var lastTab = activeTab
            fun trackDrag(x: Float) {
                val start = if (direction == LayoutDirection.Ltr) x else size.width - x
                val fraction = (start / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                dragFraction = fraction
                val target = tabAt(fraction)
                if (target != lastTab) {
                    lastTab = target
                    dragToTab(target)
                }
            }
            try {
                trackDrag(drag.position.x)
                if (horizontalDrag(drag.id) { change ->
                        change.consume()
                        trackDrag(change.position.x)
                    }) {
                    val up = currentEvent.changes.firstOrNull { it.id == drag.id }
                    if (up != null) trackDrag(up.position.x)
                }
            } finally {
                releaseFraction = dragFraction
                dragFraction = null
                gestureEnd++
            }
        }
    }) {
        val cell = maxWidth / PhoneTab.entries.size
        Spacer(Modifier.matchParentSize().wrapContentSize(Alignment.CenterStart).width(cell).fillMaxHeight()
            .graphicsLayer {
                val slide = (dragFraction ?: releaseFraction)?.let(::capsulePosition) ?: position.value
                translationX = cell.toPx() * slide * sign
            }.padding(horizontal = 4.dp)
            .background(colors.onSurface.copy(alpha = if (colors.background.luminance() < .5f) .10f else .075f), CircleShape))
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            PhoneTab.entries.forEach { tab ->
                DockTab(tab, selected == tab, dragging, Modifier.weight(1f)) { changeTab(tab) }
            }
        }
    }
}

@Composable
private fun DockTab(tab: PhoneTab, selected: Boolean, dragging: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val colorAnimation = if (dragging) snap<Color>() else tween<Color>(150)
    val tint by animateColorAsState(if (selected) colors.primary else colors.onSurface.copy(alpha = .8f),
        colorAnimation, label = "Tab tint")
    Column(modifier.heightIn(min = 56.dp).clip(CircleShape)
        .selectable(selected, interactionSource = null, indication = null, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
        Icon(tab.icon, null, Modifier.size(23.dp), tint = tint)
        Text(tab.title, fontSize = 10.sp, lineHeight = 13.sp, color = tint, fontWeight = FontWeight.SemiBold)
    }
}

private fun tabAt(fraction: Float): PhoneTab =
    PhoneTab.entries[(fraction * PhoneTab.entries.size).toInt().coerceIn(PhoneTab.entries.indices)]

private fun capsulePosition(fraction: Float): Float =
    (fraction * PhoneTab.entries.size - .5f).coerceIn(0f, PhoneTab.entries.lastIndex.toFloat())

@OptIn(ExperimentalHazeApi::class)
@Composable
internal fun FloatingChromeSurface(
    haze: HazeState? = null, modifier: Modifier = Modifier, shape: Shape = CircleShape, content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val tint = if (dark) Color(0xFF202023) else Color(0xFFFAFAFC)
    val glass = remember(colors.background, dark) {
        HazeStyle(backgroundColor = colors.background, tint = HazeTint(tint.copy(alpha = .64f)),
            blurRadius = 20.dp, noiseFactor = .025f, fallbackTint = HazeTint(tint.copy(alpha = .93f)))
    }
    val rim = remember(dark) { Brush.verticalGradient(listOf(
        Color.White.copy(alpha = if (dark) .36f else .90f), Color.White.copy(alpha = .18f),
        Color.Black.copy(alpha = if (dark) .28f else .09f))) }
    val material = if (haze?.blurEnabled == true) {
        Modifier.hazeEffect(haze, glass) { inputScale = HazeInputScale.Auto }
    } else Modifier.background(tint.copy(alpha = .90f))
    Box(modifier.fillMaxWidth().shadow(5.dp, shape).clip(shape).border(1.dp, rim, shape)) {
        // Keep label and indicator redraws out of the live backdrop effect.
        Spacer(Modifier.matchParentSize().graphicsLayer().then(material).pointerInput(Unit) {
            // Own touches between controls so they cannot reach the scrolling page underneath.
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        })
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

@Composable
private fun DockControl(icon: ImageVector, label: String, enabled: Boolean, size: Dp, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(size)) {
        Icon(icon, label, Modifier.size(23.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .65f))
    }
}

@Composable
internal fun PlaybackGlyph(playing: Boolean, size: Int, tint: Color) {
    Box(Modifier.size(size.dp).semantics { contentDescription = if (playing) "暂停" else "播放" }) {
        Crossfade(playing, animationSpec = tween(120), label = "Playback button") { active ->
            Icon(if (active) PlayerIcons.Pause else PlayerIcons.Play, null, Modifier.fillMaxSize(), tint = tint)
        }
    }
}
