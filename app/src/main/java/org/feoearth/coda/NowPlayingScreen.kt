package org.feoearth.coda

import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.media.MediaRouter2
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

private enum class NowPlayingPage { Cover, Lyrics, Comments, Queue, Playlist }
private enum class PlayerMenu(val title: String) {
    Actions("更多播放操作"), LyricSource("歌词来源"), LyricTiming("调整歌词时间"), SleepTimer("定时停止"),
}
private val PlaylistTrackSaver = Saver<Track?, String>(
    save = { it?.toJson()?.toString() }, restore = { Track.fromJson(JSONObject(it)) },
)

@Composable
internal fun PlayerScreen(
    model: CodaModel, expanded: Boolean, close: () -> Unit, onNeteaseLogin: () -> Unit,
) {
    val track = model.current
    var panel by rememberSaveable { mutableStateOf<NowPlayingPage?>(null) }
    var playlistTrack by rememberSaveable(stateSaver = PlaylistTrackSaver) { mutableStateOf<Track?>(null) }
    val lyricList = key(track?.id) { rememberLazyListState() }
    LaunchedEffect(track?.id, expanded) { if (expanded) model.loadLyrics(track) }
    MaterialTheme(colorScheme = CodaNight.copy(primary = Color.White, onPrimary = Color.Black,
        onSurfaceVariant = Color(0xFFBFBFC5))) {
        Surface(color = Color.Black, contentColor = Color.White) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val split = maxWidth >= 560.dp && maxWidth > maxHeight
                val showLandscapeVolume = maxHeight >= 420.dp
                val main = if (model.showPlayerLyrics || split) NowPlayingPage.Lyrics else NowPlayingPage.Cover
                val page = if (playlistTrack != null) NowPlayingPage.Playlist else panel ?: main
                val focus = LocalFocusManager.current
                var qualityMenu by remember { mutableStateOf(false) }
                val selectPage: (NowPlayingPage) -> Unit = { requested ->
                    focus.clearFocus()
                    qualityMenu = false
                    when (requested) {
                        NowPlayingPage.Lyrics -> {
                            if (!split) model.changePlayerLyrics(page != NowPlayingPage.Lyrics)
                            panel = null
                            playlistTrack = null
                        }
                        NowPlayingPage.Playlist -> {
                            playlistTrack = if (page == NowPlayingPage.Playlist) null else track
                        }
                        else -> {
                            panel = requested.takeUnless { it == page }
                            playlistTrack = null
                        }
                    }
                }
                BackHandler(expanded && (panel != null || playlistTrack != null)) {
                    focus.clearFocus()
                    if (playlistTrack != null) playlistTrack = null else panel = null
                }
                val touchExploration = rememberTouchExplorationEnabled()
                val canCollapse = expanded && page == NowPlayingPage.Lyrics && model.lyrics.isNotEmpty() && !touchExploration
                val playing = model.playing
                var collapsed by remember(canCollapse, playing) { mutableStateOf(false) }
                var touching by remember { mutableStateOf(false) }
                val accessibility = LocalAccessibilityManager.current
                val menuOpen = codaMenuIsOpen() || qualityMenu
                LaunchedEffect(canCollapse, playing, collapsed, touching, menuOpen) {
                    if (!canCollapse || !playing || collapsed || touching || menuOpen) return@LaunchedEffect
                    delay(accessibility?.calculateRecommendedTimeoutMillis(3_000, containsControls = true) ?: 3_000)
                    collapsed = true
                }
                val toggleControls by rememberUpdatedState { collapsed = !collapsed }
                FluidArtwork(track?.artwork, expanded, playing)
                Column(Modifier.fillMaxSize().pointerInput(Unit) {
                    // Observe touches before children consume them. Sliders and scrolls keep their own gestures.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touching = true
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.none { it.pressed }) break
                            }
                        } finally {
                            touching = false
                        }
                    }
                }.pointerInput(canCollapse) {
                    if (canCollapse) detectTapGestures { toggleControls() }
                }.safeDrawingPadding()
                    .padding(horizontal = if (split) 20.dp else 24.dp).padding(bottom = 8.dp)) {
                    PlayerHandle(expanded, close)
                    if (split) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            Column(Modifier.weight(.44f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center) {
                                    PlayerArtwork(track, minOf(maxWidth, maxHeight, 440.dp), playing = true)
                                }
                                PlayerTrackInfo(model, track, Modifier.fillMaxWidth().padding(top = 6.dp),
                                    compactCover = false, addSelected = page == NowPlayingPage.Playlist,
                                    onAdd = { selectPage(NowPlayingPage.Playlist) })
                            }
                            Column(Modifier.weight(.56f).fillMaxHeight()) {
                                PlayerContent(model, track, playlistTrack, page, lyricList, onNeteaseLogin,
                                    { selectPage(NowPlayingPage.Playlist) }, Modifier.weight(1f))
                                PlayerFooter(model, page, selectPage, collapsed, qualityMenu, { qualityMenu = it },
                                    compact = true, showVolume = showLandscapeVolume)
                            }
                        }
                    } else {
                        PortraitPlayerContent(model, track, playlistTrack, page, lyricList, selectPage, onNeteaseLogin,
                            Modifier.weight(1f))
                        PlayerFooter(model, page, selectPage, collapsed, qualityMenu, { qualityMenu = it },
                            compact = false, showVolume = true,
                            modifier = Modifier.align(Alignment.CenterHorizontally))
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberTouchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var enabled by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

@Composable
private fun PlayerHandle(expanded: Boolean, close: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(34.dp)
        .clickable(enabled = expanded, role = Role.Button, onClickLabel = "收起播放器", onClick = close)
        .semantics { contentDescription = "收起播放器" }, contentAlignment = Alignment.Center) {
        Spacer(Modifier.size(54.dp, 5.dp).background(Color.White.copy(alpha = .55f), CircleShape))
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PortraitPlayerContent(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    selectPage: (NowPlayingPage) -> Unit, onNeteaseLogin: () -> Unit, modifier: Modifier,
) {
    SharedTransitionLayout(modifier.fillMaxWidth()) {
        val sharedScope = this
        AnimatedContent(
            targetState = page, modifier = Modifier.fillMaxSize(), contentKey = { it == NowPlayingPage.Cover },
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) }, label = "Player cover and panels",
        ) { displayed ->
            val showingCover = displayed == NowPlayingPage.Cover
            val visibility = this
            val artworkMotion = with(sharedScope) {
                Modifier.sharedElement(rememberSharedContentState("player-artwork:${track?.id}"), visibility,
                    boundsTransform = { _, _ -> tween(360) })
            }
            val semantics = if (showingCover == (page == NowPlayingPage.Cover)) Modifier else Modifier.clearAndSetSemantics {}
            Column(semantics.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (showingCover) {
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center) {
                        PlayerArtwork(track, minOf(maxWidth, maxHeight, 510.dp), model.playing, artworkMotion)
                    }
                    PlayerTrackInfo(model, track, Modifier.widthIn(max = 420.dp).fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                        compactCover = false, addSelected = false, onAdd = { selectPage(NowPlayingPage.Playlist) })
                } else {
                    PlayerTrackInfo(model, track, Modifier.widthIn(max = 420.dp).fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                        compactCover = true, addSelected = displayed == NowPlayingPage.Playlist,
                        onAdd = { selectPage(NowPlayingPage.Playlist) }, artworkMotion = artworkMotion)
                    PlayerContent(model, track, playlistTrack, displayed, lyricList, onNeteaseLogin,
                        { selectPage(NowPlayingPage.Playlist) },
                        Modifier.widthIn(max = 420.dp).fillMaxWidth().weight(1f).padding(horizontal = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun PlayerContent(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    onNeteaseLogin: () -> Unit, onClosePlaylist: () -> Unit, modifier: Modifier,
) {
    AnimatedContent(page, modifier.fillMaxWidth().clipToBounds(), transitionSpec = {
        fadeIn(tween(190)) togetherWith fadeOut(tween(150))
    }, label = "Player panel") { visible ->
        when (visible) {
            NowPlayingPage.Lyrics -> LyricsPanel(model, track, lyricList)
            NowPlayingPage.Comments -> CommentsPanel(model, track, onNeteaseLogin)
            NowPlayingPage.Queue -> Column(Modifier.fillMaxSize()) {
                Text("待播队列", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("${model.playbackQueue.slots.size} 首歌曲", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                Box(Modifier.weight(1f)) { QueuePanel(model) }
            }
            NowPlayingPage.Playlist -> if (playlistTrack != null) {
                PlayerPlaylistPanel(model, playlistTrack, onNeteaseLogin, onClosePlaylist)
            }
            NowPlayingPage.Cover -> Unit
        }
    }
}

@Composable
private fun PlayerArtwork(track: Track?, size: Dp, playing: Boolean, motion: Modifier = Modifier) {
    if (track == null) return
    val scale by animateFloatAsState(if (playing) 1f else .74f,
        if (ValueAnimator.areAnimatorsEnabled()) tween(440) else snap(), label = "Paused cover scale")
    Artwork(track, Modifier.size(size * scale).then(motion).shadow(14.dp, RoundedCornerShape(12.dp)), 12.dp, 768)
}

@Composable
private fun PlayerTrackInfo(
    model: CodaModel, track: Track?, modifier: Modifier, compactCover: Boolean, addSelected: Boolean,
    onAdd: () -> Unit, artworkMotion: Modifier = Modifier,
) {
    Row(modifier.heightIn(min = if (compactCover) 72.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (compactCover && track != null) {
            Artwork(track, Modifier.size(72.dp).then(artworkMotion), 12.dp, 768)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(track?.title ?: "未在播放", fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val subtitle = listOfNotNull(track?.artist?.takeIf(String::isNotBlank),
                "试听片段".takeIf { model.playingPreview }).joinToString(" · ")
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 16.sp, lineHeight = 21.sp,
                color = Color.White.copy(alpha = .62f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (track != null) {
            if (track.localUri == null && track.id.toLongOrNull() != null) {
                PlayerButton(PlayerIcons.PlaylistAdd, "添加到歌单", selected = addSelected, onClick = onAdd)
            }
            val liked = model.favorites.any { it.id == track.id }
            PlayerButton(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                if (liked) "取消收藏" else "收藏", tint = if (liked) CodaRed else Color.White,
                onClick = { model.favorite(track) })
            PlayerTrackMenu(model, track)
        }
    }
}

@Composable
private fun PlayerTrackMenu(model: CodaModel, track: Track) {
    var menu by remember(track.id) { mutableStateOf(false) }
    var section by remember(track.id) { mutableStateOf(PlayerMenu.Actions) }
    Box {
        PlayerButton(PlayerIcons.More, PlayerMenu.Actions.title, selected = menu) {
            section = PlayerMenu.Actions
            menu = true
        }
        CodaMenu(menu, { menu = false }, section.title, preferAbove = true, contentKey = section) {
            if (section != PlayerMenu.Actions) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(13.dp))
                    .clickable(enabled = menu, role = Role.Button, onClickLabel = "返回更多播放操作") {
                        section = PlayerMenu.Actions
                    }.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(18.dp))
                    Text(section.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                CodaMenuDivider()
            }
            val disclosure = Icons.AutoMirrored.Filled.KeyboardArrowRight
            when (section) {
                PlayerMenu.Actions -> {
                    CodaMenuItem(PlayerMenu.LyricSource.title, icon = disclosure, subtitle = model.lyricSource.label) {
                        section = PlayerMenu.LyricSource
                    }
                    CodaMenuItem(PlayerMenu.LyricTiming.title, icon = disclosure, enabled = model.lyrics.isNotEmpty()) {
                        section = PlayerMenu.LyricTiming
                    }
                    if (model.lyrics.any { !it.translation.isNullOrBlank() }) {
                        CodaMenuItem(if (model.showTranslation) "隐藏歌词翻译" else "显示歌词翻译") {
                            model.changeLyricTranslation(!model.showTranslation)
                            menu = false
                        }
                    }
                    if (model.lyrics.any { !it.romanization.isNullOrBlank() }) {
                        CodaMenuItem(if (model.showRomanization) "隐藏罗马音" else "显示罗马音") {
                            model.changeLyricRomanization(!model.showRomanization)
                            menu = false
                        }
                    }
                    CodaMenuDivider()
                    CodaMenuItem(PlayerMenu.SleepTimer.title, icon = disclosure) { section = PlayerMenu.SleepTimer }
                    if (model.canDownload(track)) CodaMenuItem("下载歌曲", icon = PlayerIcons.Downloads) {
                        menu = false
                        model.download(track)
                    }
                }
                PlayerMenu.LyricSource -> Column(Modifier.selectableGroup()) {
                    LyricSource.entries.filter { it != LyricSource.Qishui || track.id.startsWith("qishui:") }.forEach { source ->
                        CodaMenuItem(source.label, selected = source == model.lyricSource) {
                            menu = false
                            model.changeLyricSource(track, source)
                        }
                    }
                }
                PlayerMenu.LyricTiming -> {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = menu && model.lyricOffset > -15_000,
                            onClick = { model.changeLyricOffset(model.lyricOffset - 100) }) { Text("延后") }
                        Text(String.format(Locale.ROOT, "%+.1f 秒", model.lyricOffset / 1000.0), fontSize = 15.sp)
                        TextButton(enabled = menu && model.lyricOffset < 15_000,
                            onClick = { model.changeLyricOffset(model.lyricOffset + 100) }) { Text("提前") }
                    }
                    CodaMenuItem("重置歌词时间", enabled = model.lyricOffset != 0L) { model.changeLyricOffset(0) }
                }
                PlayerMenu.SleepTimer -> {
                    val remaining = rememberSleepTimerRemaining(model.sleepDeadline)
                    if (remaining > 0) {
                        Text("剩余 ${timeText(remaining)}", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    for (minutes in listOf(15, 30, 45, 60, 90)) {
                        CodaMenuItem("${minutes} 分钟") {
                            menu = false
                            model.setSleepTimer(minutes)
                        }
                    }
                    if (remaining > 0) {
                        CodaMenuDivider()
                        CodaMenuItem("取消定时", destructive = true) {
                            menu = false
                            model.setSleepTimer(0)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerPlaylistPanel(model: CodaModel, track: Track, onNeteaseLogin: () -> Unit, close: () -> Unit) {
    var query by rememberSaveable(track.id) { mutableStateOf("") }
    var creating by rememberSaveable(track.id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(model.account?.id) {
        if (model.account != null && !model.cloudPlaylistsReady) model.refreshCloudPlaylists()
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("添加到歌单", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            PlayerButton(Icons.Default.Close, "关闭添加歌单", onClick = close)
        }
        if (model.account == null) {
            TextButton(onClick = onNeteaseLogin) { Text("登录网易云音乐") }
        } else {
            SearchField(query, { query = it }, "搜索歌单", { focus.clearFocus() }, capsule = true)
            val playlists = model.cloudPlaylists.filter { it.owned && !it.likedList && it.title.contains(query.trim(), true) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                item(key = "create") {
                    TextButton(onClick = { creating = true }, enabled = !model.cloudLibraryUpdating) {
                        Icon(Icons.Default.Add, null, Modifier.padding(end = 6.dp))
                        Text("新建歌单")
                    }
                }
                items(playlists, key = CatalogEntry::id) { entry ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !model.cloudLibraryUpdating) {
                        focus.clearFocus()
                        model.changeCloudPlaylist(entry, track, add = true)
                    }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Artwork(entry.displayTrack(), Modifier.size(48.dp))
                        Text(entry.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Default.Add, "加入歌单", Modifier.size(18.dp))
                    }
                }
                if (playlists.isEmpty()) item {
                    when {
                        model.cloudPlaylistsReady -> MutedText(if (query.isBlank()) "暂无可编辑歌单" else "没有找到匹配的歌单")
                        model.loginWorking -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else -> TextButton(onClick = model::refreshCloudPlaylists) { Text("重新加载歌单") }
                    }
                }
            }
            if (model.cloudLibraryUpdating) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.cloudLibraryStatus?.let { MutedText(it) }
        }
    }
    if (creating && model.account != null) CreateCloudPlaylistDialog(model) { creating = false }
}

@Composable
private fun PlayerFooter(
    model: CodaModel, page: NowPlayingPage, select: (NowPlayingPage) -> Unit,
    collapsed: Boolean, qualityMenu: Boolean, onQualityMenuChange: (Boolean) -> Unit,
    compact: Boolean, showVolume: Boolean, modifier: Modifier = Modifier,
) {
    AnimatedVisibility(!collapsed, modifier.widthIn(max = 420.dp).fillMaxWidth(),
        enter = expandVertically(tween(300)) + fadeIn(tween(240)),
        exit = shrinkVertically(tween(300)) + fadeOut(tween(200)),
    ) {
        val visibility = if (collapsed) Modifier.clearAndSetSemantics {} else Modifier
        Column(visibility.fillMaxWidth().padding(horizontal = if (compact) 0.dp else 8.dp)) {
            AnimatedVisibility(
                visible = page == NowPlayingPage.Cover || page == NowPlayingPage.Lyrics,
                enter = expandVertically(tween(220)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(220)) + fadeOut(tween(160)),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    PlayerScrubber(model, qualityMenu, onQualityMenuChange)
                    Spacer(Modifier.height(if (compact) 4.dp else 14.dp))
                    PlayerTransport(model, compact)
                    if (showVolume) {
                        Spacer(Modifier.height(if (compact) 0.dp else 16.dp))
                        PlayerVolume()
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AudioOutputButton()
                Spacer(Modifier.weight(1f))
                PlayerButton(PlayerIcons.Comments, "歌曲评论", selected = page == NowPlayingPage.Comments,
                    enabled = model.current != null) { select(NowPlayingPage.Comments) }
                PlayerButton(Icons.AutoMirrored.Filled.List, "待播队列", selected = page == NowPlayingPage.Queue) {
                    select(NowPlayingPage.Queue)
                }
                PlayerButton(PlayerIcons.Lyrics, if (page == NowPlayingPage.Lyrics && !compact) "显示封面" else "显示歌词",
                    selected = page == NowPlayingPage.Lyrics) {
                    select(NowPlayingPage.Lyrics)
                }
            }
        }
    }
}

@Composable
private fun PlayerScrubber(model: CodaModel, qualityMenu: Boolean, onQualityMenuChange: (Boolean) -> Unit) {
    val track = model.current
    val duration = model.duration.takeIf { it > 0 } ?: track?.duration ?: 0L
    val position = model.position.coerceIn(0L, duration.coerceAtLeast(0))
    var scrub by remember(track?.id, duration) { mutableStateOf<Float?>(null) }
    val fraction = scrub ?: if (duration > 0) position.toFloat() / duration else 0f
    val elapsed = scrub?.let { (it * duration).toLong() } ?: position
    PlayerSlider(fraction, { scrub = it }, {
        scrub?.let { model.seek((it * duration).toLong()) }
        scrub = null
    }, "播放进度", thickness = 7.dp, enabled = duration > 0)
    Box(Modifier.fillMaxWidth().heightIn(min = 28.dp)) {
        val secondary = Color.White.copy(alpha = .68f)
        Text(timeText(elapsed), Modifier.align(Alignment.CenterStart), fontSize = 11.sp, color = secondary)
        PlayerQualityMenu(model, qualityMenu, onQualityMenuChange, Modifier.align(Alignment.Center))
        Text("−" + timeText((duration - elapsed).coerceAtLeast(0L)), Modifier.align(Alignment.CenterEnd),
            fontSize = 11.sp, color = secondary)
    }
}

@Composable
private fun PlayerQualityMenu(model: CodaModel, menu: Boolean, onMenuChange: (Boolean) -> Unit, modifier: Modifier) {
    Box(modifier) {
        val color = Color.White.copy(alpha = .7f)
        Box(Modifier.heightIn(min = 28.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = "播放音质偏好") { onMenuChange(true) },
            contentAlignment = Alignment.Center) {
            Text("音质", Modifier.background(if (menu) Color.White.copy(alpha = .14f) else Color.Transparent, CircleShape)
                .border(Dp.Hairline, color.copy(alpha = .38f), CircleShape)
                .padding(horizontal = 9.dp, vertical = 3.dp), fontSize = 11.sp, color = color)
        }
        AudioQualityMenu(model, menu, onDismissRequest = { onMenuChange(false) }, atPlayer = true)
    }
}

@Composable
private fun PlayerTransport(model: CodaModel, compact: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 54.dp else 76.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        PlayerButton(PlayerIcons.Shuffle, "随机播放", selected = model.shuffle, onClick = model::toggleShuffle)
        IconButton(onClick = model::previous) { Icon(PlayerIcons.Previous, "上一首", Modifier.size(32.dp)) }
        IconButton(onClick = model::togglePlay, modifier = Modifier.size(if (compact) 54.dp else 64.dp)) {
            if (model.buffering) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.5.dp)
            else PlaybackGlyph(model.playing, if (compact) 38 else 46, LocalContentColor.current)
        }
        IconButton(onClick = model::next) { Icon(PlayerIcons.Next, "下一首", Modifier.size(32.dp)) }
        Box(contentAlignment = Alignment.Center) {
            PlayerButton(PlayerIcons.Repeat, when (model.repeatMode) {
                Player.REPEAT_MODE_ONE -> "单曲循环"
                Player.REPEAT_MODE_ALL -> "列表循环"
                else -> "顺序播放"
            }, selected = model.repeatMode != Player.REPEAT_MODE_OFF, onClick = model::cycleRepeat)
            if (model.repeatMode == Player.REPEAT_MODE_ONE) Text("1", fontSize = 9.sp)
        }
    }
}

@Composable
private fun PlayerButton(
    icon: ImageVector, label: String, selected: Boolean = false, tint: Color = Color.White, enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(44.dp)) {
        Box(Modifier.size(33.dp).background(if (selected) Color.White.copy(alpha = .16f) else Color.Transparent,
            RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(21.dp), tint = tint.copy(alpha = if (enabled) 1f else .4f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSlider(
    value: Float, change: (Float) -> Unit, finished: () -> Unit, label: String, thickness: Dp, enabled: Boolean = true,
) {
    Slider(value = value, onValueChange = change, onValueChangeFinished = finished, enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(30.dp).semantics { contentDescription = label },
        thumb = { Spacer(Modifier.size(1.dp, 8.dp)) }, track = {
            Box(Modifier.fillMaxWidth().height(thickness).background(Color.White.copy(alpha = .28f), CircleShape)) {
                Spacer(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0f, 1f)).background(Color.White, CircleShape))
            }
        })
}

@Composable
private fun AudioOutputButton() {
    val context = LocalContext.current
    val canSwitch = Build.VERSION.SDK_INT >= 34
    TextButton(onClick = {
        val opened = if (Build.VERSION.SDK_INT >= 34) {
            runCatching { MediaRouter2.getInstance(context).showSystemOutputSwitcher() }.getOrDefault(false)
        } else false
        if (!opened) context.getSystemService(AudioManager::class.java)
            ?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
    }, contentPadding = PaddingValues(horizontal = 2.dp)) {
        Icon(PlayerIcons.Volume, null, Modifier.size(16.dp), tint = Color.White.copy(alpha = .7f))
        Text(if (canSwitch) "音频输出" else "媒体音量", Modifier.padding(start = 5.dp),
            fontSize = 11.sp, color = Color.White.copy(alpha = .7f), maxLines = 1)
    }
}

@Composable
private fun PlayerVolume() {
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
            PlayerSlider((level.toFloat() / max.coerceAtLeast(1)).coerceIn(0f, 1f), {
                val next = (it * max).roundToInt()
                if (next != level) {
                    audio.setStreamVolume(stream, next, 0)
                    level = audio.getStreamVolume(stream)
                }
            }, {}, "媒体音量", thickness = 6.dp, enabled = max > 0 && !audio.isVolumeFixed)
        }
        Icon(PlayerIcons.Volume, null, Modifier.size(19.dp), tint = Color.White.copy(alpha = .65f))
    }
}
