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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    openPlayer: () -> Unit, onPlayerBounds: (Rect) -> Unit, showTabs: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val track = model.current
    val open by rememberUpdatedState(openPlayer)
    val density = LocalDensity.current
    val travel = with(density) { 28.dp.toPx() }
    val prediction = with(density) { 72.dp.toPx() }
    Box(Modifier.fillMaxWidth().windowInsetsPadding(insets).padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DockSurface(haze, Modifier.onGloballyPositioned { onPlayerBounds(Rect(it.positionInRoot(), it.size.toSize())) }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .playerVerticalDrag(track != null, direction = -1, onEnd = { distance, velocity ->
                        if (distance < 0 && (distance < -travel || distance + velocity * .25f < -prediction)) open()
                    }).padding(start = 8.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(enabled = track != null, onClickLabel = "打开正在播放", onClick = openPlayer)
                        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (track != null) Artwork(track, Modifier.size(40.dp), 7.dp, 128)
                        else Box(Modifier.size(40.dp).background(colors.surfaceVariant, RoundedCornerShape(7.dp)),
                            contentAlignment = Alignment.Center) {
                            Icon(PlayerIcons.Note, null, Modifier.size(22.dp), tint = colors.onSurfaceVariant.copy(alpha = .45f))
                        }
                        Column(Modifier.padding(start = 10.dp)) {
                            Text(track?.title ?: "未在播放", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 18.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (model.playingPreview) "试听片段" else track?.artist?.ifBlank { "Coda" } ?: "Coda", fontSize = 12.sp, lineHeight = 15.sp,
                                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    DockControl(PlayerIcons.Previous, "上一首", track != null, model::previous)
                    IconButton(onClick = model::togglePlay, enabled = track != null, modifier = Modifier.size(42.dp)) {
                        PlaybackGlyph(model.playing, 23,
                            colors.onSurface.copy(alpha = if (track == null) .65f else 1f))
                    }
                    DockControl(PlayerIcons.Next, "下一首", track != null, model::next)
                }
            }
            if (showTabs) DockSurface(haze) { DockTabs(selected, onTab, onDragTab) }
        }
    }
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
private fun DockSurface(haze: HazeState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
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
    val material = if (haze.blurEnabled) {
        Modifier.hazeEffect(haze, glass) { inputScale = HazeInputScale.Auto }
    } else Modifier.background(tint.copy(alpha = .90f))
    Box(modifier.fillMaxWidth().shadow(5.dp, CircleShape).clip(CircleShape).border(1.dp, rim, CircleShape)) {
        // Keep label and indicator redraws out of the live backdrop effect.
        Spacer(Modifier.matchParentSize().graphicsLayer().then(material).pointerInput(Unit) {
            // Own touches between controls so they cannot reach the scrolling page underneath.
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        })
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

@Composable
private fun DockControl(icon: ImageVector, label: String, enabled: Boolean, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(42.dp)) {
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
