package org.feoearth.coda

import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlin.math.abs

@Composable
internal fun PhoneDock(
    model: CodaModel, insets: WindowInsets, selected: PhoneTab,
    onTab: (PhoneTab) -> Unit, onDragTab: (PhoneTab) -> Unit,
    openPlayer: () -> Unit, shared: PlayerSharedLayout,
) {
    val track = model.current
    Box(Modifier.fillMaxWidth().windowInsetsPadding(insets).padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayerMiniSurface(shared, 52.dp) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).openPlayerOnSwipe(track != null, openPlayer)
                    .padding(start = 8.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DockTrackSummary(track, model.playingPreview, openPlayer, Modifier.weight(1f), shared.motion, capsule = true)
                    DockTransport(model, track != null)
                }
            }
            FloatingGlassSurface(Modifier.fillMaxWidth()) { DockTabs(selected, onTab, onDragTab) }
        }
    }
}

@Composable
internal fun TabletPlayerDock(
    model: CodaModel, insets: WindowInsets, layout: TabletBrowseLayout,
    openPlayer: () -> Unit, shared: PlayerSharedLayout,
) {
    val track = model.current
    val tint = MaterialTheme.colorScheme.onSurface
    val favorite = track != null && model.favorites.any { it.id == track.id }
    Box(Modifier.fillMaxWidth().windowInsetsPadding(insets)
        .padding(start = layout.detailStart + TabletDockInset, end = TabletDockInset, bottom = 10.dp)) {
        PlayerMiniSurface(shared, 64.dp) {
            Row(Modifier.fillMaxWidth().height(64.dp).openPlayerOnSwipe(track != null, openPlayer)
                .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                val summaryWidth = if (layout.showsDockProgress) Modifier.width(180.dp) else Modifier.weight(1f)
                DockTrackSummary(track, model.playingPreview, openPlayer, summaryWidth, shared.motion)
                if (layout.showsDockProgress) {
                    Box(Modifier.weight(1f).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                        PlaybackProgress(model, Modifier.widthIn(max = 460.dp), tint = tint, docked = true)
                    }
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PlayerMiniSurface(shared: PlayerSharedLayout, minimumHeight: Dp, content: @Composable () -> Unit) {
    val motion = shared.motion
    val density = LocalDensity.current
    val window = LocalWindowInfo.current
    var measuredHeight by remember(density, minimumHeight) { mutableStateOf(minimumHeight) }
    val covered = shared.transition.currentState && shared.transition.targetState
    // Leave the actual bar's space in the scaffold even while its visual endpoint is away.
    Box(Modifier.fillMaxWidth().heightIn(min = if (covered) measuredHeight else minimumHeight)
        .onGloballyPositioned {
            if (!covered) measuredHeight = with(density) { it.size.height.toDp() }
            val anchor = PlayerDockAnchor(Rect(it.positionInRoot(), it.size.toSize()), window.containerSize)
            if (anchor.fits(window.containerSize)) motion.dock = anchor
        }) {
        shared.transition.AnimatedVisibility(visible = { !it }, enter = EnterTransition.None, exit = ExitTransition.None) {
            val visibility = this
            val shell = with(shared) { Modifier.fillMaxWidth().shell(visibility, full = false) }
            val shape = shared.dockShape
            FloatingGlassSurface(shell.graphicsLayer {
                // The opaque player backdrop covers this glass before it is skipped.
                alpha = if (shared.usesSharedBounds) {
                    if (motion.frame.open >= .72f) 0f else 1f
                } else 1f - playerBlend(motion.frame.open, .04f, .55f)
            }, shape = shape) {
                Box(with(shared) { Modifier.fillMaxWidth().clip(shape).keepEndpointSize() }.graphicsLayer {
                    alpha = 1f - playerBlend(motion.frame.open, .04f, .51f)
                }) {
                    CompositionLocalProvider(LocalPlayerCoverTransition provides PlayerCoverTransition(shared, visibility, full = false),
                        content = content)
                }
            }
        }
    }
}

@Composable
private fun DockTrackSummary(
    track: Track?, preview: Boolean, openPlayer: () -> Unit, modifier: Modifier, motion: PlayerSharedMotion, capsule: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val radius = if (capsule) 6.dp else 7.dp
    val shape = if (capsule) ContinuousArtworkShape(radius) else RoundedCornerShape(radius)
    val artwork = Modifier.size(40.dp).then(if (capsule) Modifier.shadow(
        4.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = .15f), spotColor = Color.Black.copy(alpha = .15f),
    ) else Modifier)
    Row(modifier.onGloballyPositioned {
        if (!motion.moving) motion.dockSummary = Rect(it.positionInRoot(), it.size.toSize())
    }.clickable(enabled = track != null, onClickLabel = "打开正在播放", onClick = openPlayer)
        .padding(start = if (capsule) 4.dp else 0.dp)
        .padding(vertical = if (capsule) 6.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (track != null) PlayerCoverImage(track, artwork, radius, 128, continuous = capsule)
        else Box(artwork.background(colors.surfaceVariant, shape),
            contentAlignment = Alignment.Center) {
            Icon(PlayerIcons.Note, null, Modifier.size(22.dp), tint = colors.onSurfaceVariant.copy(alpha = .45f))
        }
        val ink = LocalContentColor.current
        Column(Modifier.padding(start = 10.dp, end = 4.dp)) {
            Text(track?.title ?: "未在播放", color = ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (preview) "试听片段" else track?.artist?.ifBlank { "Coda" } ?: "Coda",
                fontSize = 12.sp, lineHeight = 15.sp, color = ink.copy(alpha = .68f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DockTransport(model: CodaModel, enabled: Boolean, buttonSize: Dp = 42.dp, showBuffering: Boolean = false) {
    val tint = LocalContentColor.current.copy(alpha = if (enabled) 1f else .65f)
    DockControl(PlayerIcons.Previous, "上一首", enabled, buttonSize, model::previous)
    val interaction = remember { MutableInteractionSource() }
    IconButton(onClick = model::togglePlay, enabled = enabled, modifier = Modifier.size(buttonSize), interactionSource = interaction) {
        if (enabled && showBuffering && model.buffering) {
            CircularProgressIndicator(Modifier.size(20.dp), color = tint, strokeWidth = 2.dp)
        } else Box(Modifier.dockPressFeedback(interaction)) { PlaybackGlyph(model.playing, 23, tint) }
    }
    DockControl(PlayerIcons.Next, "下一首", enabled, buttonSize, model::next)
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
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                position.animateTo(selected.ordinal.toFloat(), spring(.82f, 322f))
            } else position.snapTo(selected.ordinal.toFloat())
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
        CompatibleGlassSurface(Modifier.matchParentSize().wrapContentSize(Alignment.CenterStart).width(cell).fillMaxHeight()
            .graphicsLayer {
                val slide = (dragFraction ?: releaseFraction)?.let(::capsulePosition) ?: position.value
                translationX = cell.toPx() * slide * sign
            }.padding(horizontal = 4.dp), role = GlassRole.Selection, dragging = { dragging })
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
        Icon(tab.icon, null, Modifier.size(if (tab == PhoneTab.Library) 26.dp else 23.dp), tint = tint)
        Text(tab.title, fontSize = 10.sp, lineHeight = 13.sp, color = tint, fontWeight = FontWeight.SemiBold)
    }
}

private fun tabAt(fraction: Float): PhoneTab =
    PhoneTab.entries[(fraction * PhoneTab.entries.size).toInt().coerceIn(PhoneTab.entries.indices)]

private fun capsulePosition(fraction: Float): Float =
    (fraction * PhoneTab.entries.size - .5f).coerceIn(0f, PhoneTab.entries.lastIndex.toFloat())

@Composable
private fun DockControl(icon: ImageVector, label: String, enabled: Boolean, size: Dp, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(size), interactionSource = interaction) {
        Icon(icon, label, Modifier.size(23.dp).dockPressFeedback(interaction),
            tint = LocalContentColor.current.copy(alpha = if (enabled) 1f else .65f))
    }
}

@Composable
private fun Modifier.dockPressFeedback(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val reduced = rememberPlayerReduceMotion()
    val scale by animateFloatAsState(if (pressed && !reduced) .95f else 1f,
        if (reduced) snap() else spring(.76f, 420f), label = "Dock button press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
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
