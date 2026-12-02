package org.feoearth.coda

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import kotlin.math.roundToInt

@Composable
internal fun PhoneDock(
    model: CodaModel, haze: HazeState, selected: PhoneTab, onTab: (PhoneTab) -> Unit,
    openPlayer: () -> Unit, onPlayerBounds: (Rect) -> Unit, showTabs: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val track = model.current
    val open by rememberUpdatedState(openPlayer)
    val density = LocalDensity.current
    val travel = with(density) { 28.dp.toPx() }
    val prediction = with(density) { 72.dp.toPx() }
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 14.dp, end = 14.dp, bottom = 6.dp),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            if (showTabs) DockSurface(haze) {
                val changeTab by rememberUpdatedState(onTab)
                val activeTab by rememberUpdatedState(selected)
                val direction = LocalLayoutDirection.current
                var dragFraction by remember { mutableStateOf<Float?>(null) }
                BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp).pointerInput(direction) {
                    fun trackDrag(x: Float) {
                        val start = if (direction == LayoutDirection.Ltr) x else size.width - x
                        dragFraction = (start / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                            ?: return@awaitEachGesture
                        trackDrag(drag.position.x)
                        try {
                            if (horizontalDrag(drag.id) { change ->
                                    change.consume()
                                    trackDrag(change.position.x)
                                }) {
                                val up = currentEvent.changes.firstOrNull { it.id == drag.id }
                                if (up != null) trackDrag(up.position.x)
                                // Lay out the destination only after releasing the glass capsule.
                                dragFraction?.let { PhoneTab.entries[tabIndex(it)] }
                                    ?.takeIf { it != activeTab }?.let(changeTab)
                            }
                        } finally {
                            dragFraction = null
                        }
                    }
                }) {
                    val cell = maxWidth / PhoneTab.entries.size
                    val dragged = dragFraction?.let { maxWidth * it - cell / 2 }
                    val target = dragged?.coerceIn(0.dp, maxWidth - cell) ?: cell * selected.ordinal
                    val offset by animateDpAsState(target, if (dragged != null) snap() else spring(.82f, 322f), label = "Tab position")
                    Spacer(Modifier.matchParentSize().wrapContentSize(Alignment.CenterStart).offset { IntOffset(offset.roundToPx(), 0) }
                        .width(cell).fillMaxHeight().padding(horizontal = 4.dp)
                        .background(colors.onSurface.copy(alpha = if (isSystemInDarkTheme()) .10f else .075f), CircleShape))
                    Row(Modifier.fillMaxWidth().selectableGroup()) {
                        PhoneTab.entries.forEach { tab ->
                            val active = selected == tab
                            val highlighted = dragFraction?.let { tabIndex(it) == tab.ordinal } ?: active
                            val tint by animateColorAsState(if (highlighted) colors.primary else colors.onSurface, tween(150), label = "Tab icon")
                            val labelTint by animateColorAsState(if (highlighted) colors.onPrimaryContainer else colors.onSurface,
                                tween(150), label = "Tab text")
                            Column(Modifier.weight(1f).heightIn(min = 46.dp).clip(CircleShape)
                                .selectable(active, role = Role.Tab) { onTab(tab) }, horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Icon(tab.icon, null, Modifier.size(22.dp), tint = tint)
                                Text(tab.title, fontSize = 10.sp, lineHeight = 13.sp,
                                    color = labelTint, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun tabIndex(fraction: Float): Int =
    (fraction * PhoneTab.entries.size).toInt().coerceIn(PhoneTab.entries.indices)

@OptIn(ExperimentalHazeApi::class)
@Composable
private fun DockSurface(haze: HazeState, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val tint = if (dark) Color(0xFF202023) else Color(0xFFFAFAFC)
    val glass = remember(colors.background, dark) {
        HazeStyle(backgroundColor = colors.background, tint = HazeTint(tint.copy(alpha = .64f)),
            blurRadius = 20.dp, noiseFactor = .025f, fallbackTint = HazeTint(tint.copy(alpha = .93f)))
    }
    val rim = remember(dark) { Brush.verticalGradient(listOf(
        Color.White.copy(alpha = if (dark) .36f else .90f), Color.White.copy(alpha = .18f),
        Color.Black.copy(alpha = if (dark) .28f else .09f))) }
    Box(modifier.fillMaxWidth().shadow(5.dp, CircleShape).clip(CircleShape)
        .hazeEffect(haze, glass) { inputScale = HazeInputScale.Auto }.border(1.dp, rim, CircleShape)) {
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
internal fun ArtworkBackdrop(url: String?) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(Color(0xFF313139))) {
        if (url != null) {
            // Decode a small sample for a soft, cover-coloured backdrop even on Android 8–11.
            val request = remember(context, url) { ImageRequest.Builder(context).data(coverUrl(url, 128)).size(12, 12).precision(Precision.EXACT).build() }
            AsyncImage(request, null, Modifier.fillMaxSize().blur(32.dp), contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color.Black.copy(alpha = .39f), Color.Black.copy(alpha = .49f), Color.Black.copy(alpha = .74f)))))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerScreen(model: CodaModel, expanded: Boolean, close: () -> Unit) {
    val track = model.current
    var lyrics by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(track?.id, lyrics) { if (lyrics) model.loadLyrics(track) }
    BackHandler(expanded && (sheet != null || lyrics)) { if (sheet != null) sheet = null else lyrics = false }
    MaterialTheme(colorScheme = CodaNight.copy(primary = Color.White, onPrimary = Color.Black,
        onSurfaceVariant = Color(0xFFBFBFC5))) {
        Surface(color = Color.Black, contentColor = Color.White) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                FluidArtwork(track?.artwork, expanded, model.playing)
                val landscape = maxWidth > maxHeight
                val details: @Composable (Boolean) -> Unit = { showLyrics ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (showLyrics && track != null) {
                            Artwork(track, Modifier.size(58.dp), 8.dp, 128)
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(track?.title ?: "未在播放", fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(track?.artist?.takeIf(String::isNotBlank),
                                "试听片段".takeIf { model.playingPreview }).joinToString(" · "), fontSize = 17.sp, lineHeight = 21.sp, color = Color.White.copy(alpha = .73f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (track != null) {
                            val liked = model.favorites.any { it.id == track.id }
                            IconButton(onClick = { model.favorite(track) }) {
                                Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    if (liked) "取消收藏" else "收藏", tint = if (liked) CodaRed else Color.White)
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(PlayerIcons.More, "更多播放操作") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                listOf("播放音质", "评论", "待播队列").forEach { name ->
                                    DropdownMenuItem(text = { Text(name) }, onClick = { menu = false; sheet = name })
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(35.dp)
                        .clickable(enabled = expanded, role = Role.Button, onClickLabel = "收起播放器", onClick = close)
                        .semantics { contentDescription = "收起播放器" }, contentAlignment = Alignment.Center) {
                        Spacer(Modifier.size(54.dp, 5.dp).background(Color.White.copy(alpha = .55f), CircleShape))
                    }
                    val hero: @Composable BoxWithConstraintsScope.(Boolean) -> Unit = { showLyrics ->
                        if (showLyrics) Column(Modifier.fillMaxSize()) { LyricsPanel(model, track) }
                        else if (track != null) {
                            val size = minOf(maxWidth, maxHeight, 470.dp)
                            val bounce = remember { Animatable(1f) }
                            LaunchedEffect(model.playing, showLyrics) {
                                bounce.snapTo(1f)
                                if (model.playing && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                                    bounce.animateTo(1.055f, tween(170, easing = LinearOutSlowInEasing))
                                    bounce.animateTo(1f, spring(.76f, 224f))
                                }
                            }
                            Artwork(track, Modifier.size(size).graphicsLayer {
                                scaleX = bounce.value
                                scaleY = bounce.value
                            }.shadow(14.dp, RoundedCornerShape(12.dp)), 12.dp, 1024)
                        }
                    }
                    if (landscape) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            AnimatedContent(lyrics, Modifier.weight(1f).fillMaxHeight(),
                                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) }, label = "Landscape lyrics") { showLyrics ->
                                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { hero(showLyrics) }
                            }
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                Crossfade(lyrics, animationSpec = tween(180), label = "Track header") { details(it) }
                                PlayerControls(model, lyrics, { lyrics = !lyrics }, { sheet = it })
                            }
                        }
                    } else {
                        AnimatedContent(lyrics, Modifier.weight(1f).fillMaxWidth(),
                            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "Portrait lyrics") { showLyrics ->
                            Column(Modifier.fillMaxSize()) {
                                if (showLyrics) details(true)
                                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center) { hero(showLyrics) }
                                if (!showLyrics) details(false)
                            }
                        }
                        PlayerControls(model, lyrics, { lyrics = !lyrics }, { sheet = it })
                    }
                }
            }
        }
        if (sheet != null) ModalBottomSheet(onDismissRequest = { sheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.82f).padding(horizontal = 20.dp)) {
                Text(sheet.orEmpty(), fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp))
                when (sheet) {
                    "评论" -> CommentsPanel(model, track)
                    "待播队列" -> QueuePanel(model)
                    "播放音质" -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        AudioQuality.entries.forEach { quality ->
                            Row(Modifier.fillMaxWidth().clickable { model.changeAudioQuality(quality); sheet = null }
                                .padding(vertical = 12.dp)) {
                                Text(quality.label, Modifier.weight(1f))
                                if (model.audioQuality == quality) Icon(Icons.Default.Check, "已选择")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerControls(model: CodaModel, lyrics: Boolean, toggleLyrics: () -> Unit, show: (String) -> Unit) {
    var scrub by remember(model.current?.id) { mutableStateOf<Float?>(null) }
    val duration = model.duration.takeIf { it > 0 } ?: model.current?.duration ?: 0L
    val fraction = scrub ?: if (duration > 0) (model.position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val elapsed = if (scrub == null) model.position else (fraction * duration).toLong()
    ThinSlider(fraction, { scrub = it }, {
        scrub?.let { model.seek((it * duration).toLong()) }
        scrub = null
    }, "播放进度", duration > 0)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(timeText(elapsed), fontSize = 11.sp, color = Color.White.copy(alpha = .70f))
        Text("−" + timeText((duration - elapsed).coerceAtLeast(0L)), fontSize = 11.sp, color = Color.White.copy(alpha = .70f))
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        ToolButton(PlayerIcons.Shuffle, "随机播放", selected = model.shuffle, action = model::toggleShuffle)
        IconButton(onClick = model::previous) { Icon(PlayerIcons.Previous, "上一首", Modifier.size(33.dp)) }
        IconButton(onClick = model::togglePlay, modifier = Modifier.size(58.dp)) {
            if (model.buffering) CircularProgressIndicator(Modifier.size(33.dp), color = Color.White, strokeWidth = 3.dp)
            else PlaybackGlyph(model.playing, 44, LocalContentColor.current)
        }
        IconButton(onClick = model::next) { Icon(PlayerIcons.Next, "下一首", Modifier.size(33.dp)) }
        Box(contentAlignment = Alignment.Center) {
            ToolButton(PlayerIcons.Repeat, when (model.repeatMode) {
                Player.REPEAT_MODE_ONE -> "单曲循环"
                Player.REPEAT_MODE_ALL -> "列表循环"
                else -> "顺序播放"
            }, selected = model.repeatMode != Player.REPEAT_MODE_OFF, action = model::cycleRepeat)
            if (model.repeatMode == Player.REPEAT_MODE_ONE) Text("1", fontSize = 9.sp)
        }
    }
    DeviceVolume()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { show("播放音质") }) { Text(model.audioQuality.label, color = Color.White.copy(alpha = .78f)) }
        Spacer(Modifier.weight(1f))
        ToolButton(PlayerIcons.Comments, "评论", action = { show("评论") })
        ToolButton(Icons.AutoMirrored.Filled.List, "待播队列", action = { show("待播队列") })
        ToolButton(PlayerIcons.Lyrics, if (lyrics) "显示封面" else "显示歌词", selected = lyrics, action = toggleLyrics)
    }
}

@Composable
private fun PlaybackGlyph(playing: Boolean, size: Int, tint: Color) {
    Box(Modifier.size(size.dp).semantics { contentDescription = if (playing) "暂停" else "播放" }) {
        Crossfade(playing, animationSpec = tween(120), label = "Playback button") { active ->
            Icon(if (active) PlayerIcons.Pause else PlayerIcons.Play, null, Modifier.fillMaxSize(), tint = tint)
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean = false, action: () -> Unit) {
    IconButton(onClick = action) {
        Box(Modifier.size(33.dp).background(if (selected) Color.White.copy(alpha = .20f) else Color.Transparent,
            RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(21.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThinSlider(value: Float, change: (Float) -> Unit, finished: () -> Unit, label: String, enabled: Boolean = true) {
    Slider(value = value, onValueChange = change, onValueChangeFinished = finished, enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(30.dp).semantics { contentDescription = label },
        thumb = { Spacer(Modifier.size(1.dp, 8.dp)) }, track = {
            Box(Modifier.fillMaxWidth().height(5.dp).background(Color.White.copy(alpha = .28f), CircleShape)) {
                Spacer(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0f, 1f)).background(Color.White, CircleShape))
            }
        })
}

@Composable
private fun DeviceVolume() {
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val stream = AudioManager.STREAM_MUSIC
    val max = audio.getStreamMaxVolume(stream)
    var level by remember { mutableIntStateOf(audio.getStreamVolume(stream)) }
    DisposableEffect(context, audio) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { level = audio.getStreamVolume(stream) }
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(PlayerIcons.Volume, null, Modifier.size(14.dp), tint = Color.White.copy(alpha = .65f))
        Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            ThinSlider((level.toFloat() / max.coerceAtLeast(1)).coerceIn(0f, 1f), {
                val next = (it * max).roundToInt()
                if (next != level) {
                    audio.setStreamVolume(stream, next, 0)
                    level = audio.getStreamVolume(stream)
                }
            }, {}, "媒体音量", enabled = max > 0 && !audio.isVolumeFixed)
        }
        Icon(PlayerIcons.Volume, null, Modifier.size(20.dp), tint = Color.White.copy(alpha = .65f))
    }
}
