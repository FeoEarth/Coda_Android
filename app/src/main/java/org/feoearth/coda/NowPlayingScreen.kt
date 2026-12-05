package org.feoearth.coda

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.SideEffect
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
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
    model: CodaModel, expanded: Boolean, transitioning: Boolean, close: () -> Unit, onNeteaseLogin: () -> Unit, openCollection: (CatalogEntry) -> Unit,
    modifier: Modifier, viewport: Modifier, backgroundOpacity: () -> Float, foregroundOpacity: () -> Float,
    cover: PlayerCoverAnchors, globalCover: Boolean,
) {
    val track = model.current
    var panel by rememberSaveable { mutableStateOf<NowPlayingPage?>(null) }
    var playlistTrack by rememberSaveable(stateSaver = PlaylistTrackSaver) { mutableStateOf<Track?>(null) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var controlActivity by remember { mutableIntStateOf(0) }
    var touchingControls by remember { mutableStateOf(false) }
    val lyricList = key(track?.id) { rememberLazyListState() }
    LaunchedEffect(track?.id) { if (playlistTrack != null) playlistTrack = track }
    MaterialTheme(colorScheme = CodaNight.copy(primary = Color.White, onPrimary = Color.Black,
        onSurfaceVariant = Color(0xFFBFBFC5))) {
        Box(modifier.fillMaxSize()) {
            val toasts = LocalCodaToasts.current
            Box(Modifier.fillMaxSize().then(viewport).graphicsLayer { alpha = backgroundOpacity() }
                .glassSource(expanded && (codaMenuIsOpen() || toasts?.currentSnackbarData != null)).background(Color.Black)) {
                FluidArtwork(track?.id, track?.artwork, animate = expanded && !transitioning, playing = model.playing)
            }
            BoxWithConstraints(Modifier.fillMaxSize().then(viewport).onGloballyPositioned { cover.fullViewport = it }
                .graphicsLayer { alpha = foregroundOpacity() }) {
                val layoutInsets = if (panel == NowPlayingPage.Comments && playlistTrack == null) {
                    WindowInsets.systemBars.union(WindowInsets.displayCutout)
                } else WindowInsets.safeDrawing
                val insets = layoutInsets.asPaddingValues()
                val direction = LocalLayoutDirection.current
                val safeWidth = (maxWidth - insets.calculateLeftPadding(direction) - insets.calculateRightPadding(direction)).coerceAtLeast(0.dp)
                val safeHeight = (maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding()).coerceAtLeast(0.dp)
                val layout = NowPlayingLayout.forWindow(safeWidth, safeHeight,
                    tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600)
                val tabletPortrait = layout == NowPlayingLayout.TabletPortrait
                val landscape = layout == NowPlayingLayout.Landscape
                val main = if (model.showPlayerLyrics || layout.showsSidePanel) NowPlayingPage.Lyrics else NowPlayingPage.Cover
                val page = if (playlistTrack != null) NowPlayingPage.Playlist else panel ?: main
                val focus = LocalFocusManager.current
                var qualityMenu by remember(track?.id) { mutableStateOf(false) }
                val selectPage: (NowPlayingPage) -> Unit = { requested ->
                    focus.clearFocus()
                    qualityMenu = false
                    when (requested) {
                        NowPlayingPage.Lyrics -> {
                            if (!layout.showsSidePanel) model.changePlayerLyrics(page != NowPlayingPage.Lyrics)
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
                val usesLyricsOverlay = layout != NowPlayingLayout.TabletLandscape && page == NowPlayingPage.Lyrics
                val lyricState = model.lyricsStore.forTrack(track)
                val hasLyrics = lyricState.document?.lines?.isNotEmpty() == true
                val lyricsResolved = lyricState.resolved
                val canCollapse = expanded && !transitioning && usesLyricsOverlay && hasLyrics && !touchExploration
                val playing = model.playing
                val controlsCollapsed = collapsed && usesLyricsOverlay && !touchExploration && (hasLyrics || !lyricsResolved)
                val reveal = {
                    controlActivity++
                    collapsed = false
                }
                val controlTouch: (Boolean) -> Unit = { pressed ->
                    touchingControls = pressed
                    reveal()
                }
                val accessibility = LocalAccessibilityManager.current
                val menuOpen = codaMenuIsOpen() || qualityMenu
                LaunchedEffect(page, playing, touchExploration) { reveal() }
                LaunchedEffect(track?.id, hasLyrics, lyricsResolved) {
                    if (lyricsResolved && !hasLyrics) reveal() else controlActivity++
                }
                LaunchedEffect(canCollapse, playing, collapsed, touchingControls, menuOpen, controlActivity, layout) {
                    if (!canCollapse || !playing || collapsed || touchingControls || menuOpen) return@LaunchedEffect
                    delay(accessibility?.calculateRecommendedTimeoutMillis(3_000, containsControls = true) ?: 3_000)
                    collapsed = true
                }
                val toggleControls by rememberUpdatedState {
                    if (canCollapse && !collapsed && !touchingControls && !menuOpen) {
                        controlActivity++
                        collapsed = true
                    } else reveal()
                }
                val lyricsPresentation = LyricsPresentation(
                    visible = page == NowPlayingPage.Lyrics,
                    transitioning = transitioning,
                    controlsVisible = !controlsCollapsed,
                    onScrollControls = if (canCollapse) { visible ->
                        if (visible) reveal()
                        else if (playing && !touchingControls && !menuOpen) collapsed = true
                    } else null,
                )
                val blankTaps = Modifier.pointerInput(canCollapse, controlsCollapsed) {
                    if (canCollapse || controlsCollapsed) detectTapGestures { toggleControls() }
                }
                CompositionLocalProvider(LocalContentColor provides Color.White, LocalLyricsPresentation provides lyricsPresentation) {
                    Box(Modifier.matchParentSize()) {
                        if (landscape) {
                            PhoneLandscapePlayer(model, track, playlistTrack, page, lyricList, selectPage, onNeteaseLogin,
                                expanded, close, controlsCollapsed, qualityMenu, { qualityMenu = it }, controlTouch,
                                Modifier.fillMaxSize().then(blankTaps).windowInsetsPadding(layoutInsets), openCollection)
                        } else if (layout == NowPlayingLayout.TabletLandscape) {
                            Column(Modifier.fillMaxSize().windowInsetsPadding(layoutInsets).padding(bottom = 8.dp)) {
                                PlayerHandle(expanded, close, 44.dp)
                                Spacer(Modifier.height(11.dp))
                                TabletLandscapePlayer(model, track, playlistTrack, page, lyricList, selectPage, onNeteaseLogin,
                                    qualityMenu, { qualityMenu = it }, Modifier.weight(1f), openCollection)
                            }
                        } else {
                            SideEffect { cover.panel = page != NowPlayingPage.Cover }
                            CompositionLocalProvider(LocalCoverEndpoint provides CoverEndpoint(cover, CoverSlot.Large)) {
                                PortraitPlayerWithControls(model, track, playlistTrack, page, lyricList, selectPage, onNeteaseLogin,
                                    controlsCollapsed, qualityMenu, { qualityMenu = it }, tabletPortrait, expanded, close,
                                    controlTouch, Modifier.fillMaxSize().then(blankTaps).windowInsetsPadding(layoutInsets), openCollection)
                            }
                            if (!globalCover && track != null) PlayerCoverOverlay(track, cover)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.observeControlTouches(enabled: Boolean, onPressed: (Boolean) -> Unit): Modifier {
    val callback by rememberUpdatedState(onPressed)
    return if (!enabled) this else pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            callback(true)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                callback(false)
            }
        }
    }.pointerInput(Unit) { detectTapGestures {} }
}

@Composable
private fun PhoneLandscapePlayer(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    selectPage: (NowPlayingPage) -> Unit, onNeteaseLogin: () -> Unit, expanded: Boolean, close: () -> Unit,
    collapsed: Boolean, qualityMenu: Boolean, onQualityMenuChange: (Boolean) -> Unit,
    onControlPress: (Boolean) -> Unit, modifier: Modifier, openCollection: (CatalogEntry) -> Unit,
) {
    BoxWithConstraints(modifier.testTag("landscapeNowPlaying")) {
        val text = playerMetadataText(split = true)
        val plan = PhoneLandscapePlayerPlan(maxWidth, maxHeight, text.height)
        val metadata = PlayerMetadataPlan(plan.maxMetadataWidth, text.height, text.titleEm, track.actionCount)
        val metadataWidth = plan.metadataWidth(metadata.preferredWidth)
        Row(Modifier.fillMaxWidth().padding(top = PhoneLandscapePlayerPlan.ContentTop, end = plan.trailingInset).height(plan.contentHeight)) {
            Box(Modifier.width(plan.leftWidth).fillMaxHeight()) {
                if (plan.coverSize > 0.dp) {
                    Box(Modifier.align(Alignment.TopCenter).size(plan.coverSize).testTag("landscapePlayerArtwork"),
                        contentAlignment = Alignment.Center) {
                        PlayerArtwork(track, plan.coverSize, model.playing, pausedScale = .95f, continuous = true, openCollection = openCollection)
                    }
                }
                PlayerTrackInfo(model, track, Modifier.align(Alignment.BottomCenter).offset(y = -plan.metadataBottom)
                    .width(metadataWidth), PlayerMetadataPlan(metadataWidth, text.height, text.titleEm, track.actionCount),
                    addSelected = page == NowPlayingPage.Playlist, onAdd = { selectPage(NowPlayingPage.Playlist) },
                    split = true, openCollection = openCollection)
            }
            Box(Modifier.width(plan.panelWidth).fillMaxHeight()) {
                val lyrics = page == NowPlayingPage.Lyrics
                val hasLyrics = lyrics && model.lyricsStore.forTrack(track).document?.lines?.isNotEmpty() == true
                val controls = lyricOverlayInsets(hasLyrics, collapsed, plan.metrics)
                PlayerContent(model, track, playlistTrack, page, lyricList, onNeteaseLogin,
                    { selectPage(NowPlayingPage.Playlist) },
                    Modifier.fillMaxSize().padding(bottom = when {
                        hasLyrics -> 0.dp
                        lyrics -> plan.metrics.overlayHeight
                        else -> plan.metrics.utilityHeight
                    }), controls)
                FloatingPlaybackControls(model, page, selectPage, plan.controlsWidth, plan.metrics, allowsCover = false,
                    collapsed, qualityMenu, onQualityMenuChange, onControlPress, Modifier.fillMaxSize())
            }
        }
        Box(Modifier.align(Alignment.TopCenter).width(PhoneLandscapePlayerPlan.HandleTouchWidth).height(PhoneLandscapePlayerPlan.ContentTop)
            .clickable(enabled = expanded, role = Role.Button, onClickLabel = "收起播放器", onClick = close),
            contentAlignment = Alignment.TopCenter) {
            Spacer(Modifier.padding(top = PhoneLandscapePlayerPlan.VerticalInset)
                .size(PhoneLandscapePlayerPlan.HandleWidth, PhoneLandscapePlayerPlan.HandleHeight)
                .background(Color.White.copy(alpha = .55f), CircleShape))
        }
    }
}

@Composable
private fun FloatingPlaybackControls(
    model: CodaModel, page: NowPlayingPage, selectPage: (NowPlayingPage) -> Unit, width: Dp,
    metrics: PlayerControlMetrics, allowsCover: Boolean, collapsed: Boolean, qualityMenu: Boolean,
    onQualityMenuChange: (Boolean) -> Unit, onControlPress: (Boolean) -> Unit, modifier: Modifier,
) {
    val lyrics = page == NowPlayingPage.Lyrics
    val full = lyrics || page == NowPlayingPage.Cover
    val transition = updateTransition(!collapsed, label = "Floating lyric controls")
    val reduced = !ValueAnimator.areAnimatorsEnabled()
    Box(modifier) {
        if (lyrics) {
            val annotation = transition.animateFloat(transitionSpec = {
                if (reduced) snap() else tween(240, if (targetState) 0 else 100, FastOutSlowInEasing)
            }, label = "Lyric annotations") { if (it) 1f else 0f }
            LyricAnnotationButtons(model, visible = true, modifier = Modifier.align(Alignment.BottomEnd)
                .height(44.dp)
                .then(if (collapsed) Modifier.clearAndSetSemantics {} else Modifier)
                .graphicsLayer {
                    val progress = annotation.value
                    alpha = progress
                    if (!reduced) {
                        translationY = (-metrics.overlayHeight * progress + 64.dp * (1 - progress)).toPx()
                        scaleX = .82f + .18f * progress
                        scaleY = scaleX
                    } else translationY = -metrics.overlayHeight.toPx()
                }, enabled = !collapsed)
        }
        if (!full) {
            PlayerUtilityBar(model, page, selectPage, allowsCover, Modifier.align(Alignment.BottomCenter)
                .width(width).height(metrics.utilityHeight))
        } else {
            Column(Modifier.align(Alignment.BottomCenter).width(width).observeControlTouches(!collapsed, onControlPress)
                .then(if (collapsed) Modifier.clearAndSetSemantics {} else Modifier)) {
                PlayerControlLayer(transition, metrics.progressHeight, 180.dp, 25, 75) {
                    PlayerScrubber(model, qualityMenu, onQualityMenuChange, metrics, enabled = !collapsed)
                }
                Spacer(Modifier.height(metrics.progressGap))
                PlayerControlLayer(transition, metrics.transportHeight, 165.dp, 50, 50) {
                    PlayerTransport(model, compact = false, metrics = metrics, enabled = !collapsed)
                }
                Spacer(Modifier.height(metrics.transportGap))
                PlayerControlLayer(transition, metrics.volumeHeight, 148.dp, 75, 25) {
                    PlayerVolume(thickness = metrics.sliderHeight, sliderHeight = metrics.volumeHeight, enabled = !collapsed)
                }
                Spacer(Modifier.height(metrics.utilityGap))
                PlayerControlLayer(transition, metrics.utilityHeight, 128.dp, 100, 0) {
                    PlayerUtilityBar(model, page, selectPage, allowsCover, Modifier.fillMaxHeight(), enabled = !collapsed)
                }
            }
        }
    }
}

private fun lyricOverlayInsets(lyrics: Boolean, collapsed: Boolean, metrics: PlayerControlMetrics) =
    if (lyrics) LyricControlsInsets(if (collapsed) 0.dp else metrics.overlayHeight, metrics.overlayHeight, fullHeightAnchor = true)
    else LyricControlsInsets()

@Composable
private fun PlayerControlLayer(
    transition: Transition<Boolean>, height: Dp, offset: Dp, showDelay: Int, hideDelay: Int, content: @Composable () -> Unit,
) {
    val reduced = !ValueAnimator.areAnimatorsEnabled()
    val fraction = transition.animateFloat(transitionSpec = {
        if (reduced) snap() else tween(240, if (targetState) showDelay else hideDelay, FastOutSlowInEasing)
    }, label = "Player control row") { if (it) 1f else 0f }
    Box(Modifier.fillMaxWidth().height(height).graphicsLayer {
        alpha = fraction.value
        if (!reduced) translationY = offset.toPx() * (1f - fraction.value)
    }, contentAlignment = Alignment.Center) { content() }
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
private fun PlayerHandle(expanded: Boolean, close: () -> Unit, width: Dp) {
    Box(Modifier.fillMaxWidth().height(34.dp)
        .clickable(enabled = expanded, role = Role.Button, onClickLabel = "收起播放器", onClick = close)
        .semantics { contentDescription = "收起播放器" }, contentAlignment = Alignment.TopCenter) {
        Spacer(Modifier.padding(top = 8.dp).size(width, 5.dp).background(Color.White.copy(alpha = .55f), CircleShape))
    }
}

@Composable
private fun TabletLandscapePlayer(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    selectPage: (NowPlayingPage) -> Unit, onNeteaseLogin: () -> Unit, qualityMenu: Boolean,
    onQualityMenuChange: (Boolean) -> Unit, modifier: Modifier, openCollection: (CatalogEntry) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = tabletPlayerColumns(maxWidth)
        val compact = maxHeight < 740.dp
        val text = playerMetadataText(split = true)
        val metadata = PlayerMetadataPlan(columns.controlsWidth, text.height, text.titleEm, track.actionCount)
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(columns.playbackWidth).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(Modifier.width(columns.controlsWidth), horizontalAlignment = Alignment.CenterHorizontally) {
                        BoxWithConstraints(Modifier.weight(1f, fill = false).fillMaxWidth()
                            .padding(bottom = if (compact) 24.dp else 32.dp), contentAlignment = Alignment.Center) {
                            val cover = minOf(maxWidth, maxHeight)
                            if (cover > 0.dp) Box(Modifier.size(cover), contentAlignment = Alignment.Center) {
                                PlayerArtwork(track, cover, model.playing, pausedScale = .95f)
                            }
                        }
                        PlayerTrackInfo(model, track, Modifier.fillMaxWidth(), metadata,
                            addSelected = page == NowPlayingPage.Playlist, onAdd = { selectPage(NowPlayingPage.Playlist) },
                            split = true, openCollection = openCollection)
                        Spacer(Modifier.height(8.dp))
                        PlayerPlaybackControls(model, qualityMenu, onQualityMenuChange, compact, showVolume = true)
                    }
                }
                Spacer(Modifier.height(16.dp))
                PlayerUtilityBar(model, page, selectPage, allowsCover = false, modifier = Modifier.width(columns.controlsWidth))
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(end = columns.trailingInset)) {
                PlayerContent(model, track, playlistTrack, page, lyricList, onNeteaseLogin,
                    { selectPage(NowPlayingPage.Playlist) }, Modifier.weight(1f))
                Spacer(Modifier.height(8.dp))
                LyricAnnotationButtons(model, page == NowPlayingPage.Lyrics, Modifier.height(44.dp))
            }
        }
    }
}

private val Track?.actionCount: Int get() = if (this == null) 0 else if (libraryProvider == null) 2 else 3

private data class PlayerMetadataText(val height: Dp, val titleEm: Dp)

@Composable
private fun playerMetadataText(split: Boolean = false) = with(LocalDensity.current) {
    val title = if (split) 17.sp else 20.sp
    val lines = if (split) 22.sp.toDp() + 20.sp.toDp() + 4.dp else 25.sp.toDp() * 2 + 2.dp
    PlayerMetadataText(maxOf(56.dp, lines + 4.dp), title.toDp())
}

@Composable
private fun PortraitPlayerWithControls(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    selectPage: (NowPlayingPage) -> Unit, onNeteaseLogin: () -> Unit, collapsed: Boolean, qualityMenu: Boolean,
    onQualityMenuChange: (Boolean) -> Unit, tablet: Boolean, expanded: Boolean, close: () -> Unit,
    onControlPress: (Boolean) -> Unit, modifier: Modifier, openCollection: (CatalogEntry) -> Unit,
) {
    BoxWithConstraints(modifier.testTag("portraitNowPlaying"), contentAlignment = Alignment.TopCenter) {
        val text = playerMetadataText()
        val columns = PortraitPlayerPlan(maxWidth, maxHeight, tablet, text.height)
        val coverHeader = PlayerMetadataPlan(columns.controlsWidth, text.height, text.titleEm, track.actionCount)
        val panelHeader = PlayerMetadataPlan(columns.controlsWidth, text.height, text.titleEm, track.actionCount, hasArtwork = track != null)
        val plan = PortraitPlayerPlan(maxWidth, maxHeight, tablet, coverHeader.height)
        val lyrics = page == NowPlayingPage.Lyrics && model.lyricsStore.forTrack(track).document?.lines?.isNotEmpty() == true
        Box(Modifier.padding(top = plan.top, bottom = plan.bottom).width(plan.artworkWidth).fillMaxHeight()) {
            PortraitPlayerContent(model, track, playlistTrack, page, lyricList, selectPage, onNeteaseLogin,
                plan, coverHeader, panelHeader, lyricOverlayInsets(lyrics, collapsed, plan.metrics), lyrics, openCollection)
            FloatingPlaybackControls(model, page, selectPage, plan.controlsWidth, plan.metrics, allowsCover = true,
                collapsed, qualityMenu, onQualityMenuChange, onControlPress,
                Modifier.align(Alignment.BottomCenter).width(plan.controlsWidth).fillMaxHeight())
        }
        PlayerHandle(expanded, close, if (tablet) 44.dp else PhoneLandscapePlayerPlan.HandleWidth)
    }
}

@Composable
private fun PortraitPlayerContent(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    selectPage: (NowPlayingPage) -> Unit, onNeteaseLogin: () -> Unit, plan: PortraitPlayerPlan,
    coverHeader: PlayerMetadataPlan, panelHeader: PlayerMetadataPlan,
    controls: LyricControlsInsets, hasLyrics: Boolean, openCollection: (CatalogEntry) -> Unit,
) {
    AnimatedContent(
        targetState = page, modifier = Modifier.fillMaxSize(), contentKey = { it == NowPlayingPage.Cover },
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(180)) }, label = "Player cover and panels",
    ) { displayed ->
        val showingCover = displayed == NowPlayingPage.Cover
        val semantics = if (displayed == page) Modifier else Modifier.clearAndSetSemantics {}
        CompositionLocalProvider(LocalCoverEndpoint provides LocalCoverEndpoint.current?.copy(
            slot = if (showingCover) CoverSlot.Large else CoverSlot.Panel)) {
            Column(semantics.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (showingCover) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PlayerArtwork(track, plan.coverSize, model.playing,
                            openCollection = openCollection, tag = "portraitLargeArtwork")
                    }
                    Spacer(Modifier.height(20.dp))
                    PlayerTrackInfo(model, track, Modifier.width(plan.controlsWidth), coverHeader,
                        addSelected = false, onAdd = { selectPage(NowPlayingPage.Playlist) },
                        openCollection = openCollection)
                    Spacer(Modifier.height(12.dp))
                    Spacer(Modifier.height(plan.metrics.overlayHeight))
                } else {
                    PlayerTrackInfo(model, track, Modifier.width(plan.controlsWidth), panelHeader,
                        addSelected = displayed == NowPlayingPage.Playlist,
                        onAdd = { selectPage(NowPlayingPage.Playlist) },
                        openCollection = openCollection)
                    Spacer(Modifier.height(if (plan.narrow) 8.dp else 16.dp))
                    val reserved = when {
                        displayed == NowPlayingPage.Lyrics && hasLyrics -> 0.dp
                        displayed == NowPlayingPage.Lyrics -> plan.metrics.overlayHeight
                        else -> plan.metrics.utilityHeight
                    }
                    PlayerContent(model, track, playlistTrack, displayed, lyricList, onNeteaseLogin,
                        { selectPage(NowPlayingPage.Playlist) },
                        Modifier.width(plan.controlsWidth).weight(1f).padding(bottom = reserved), controls)
                }
            }
        }
    }
}

@Composable
private fun PlayerContent(
    model: CodaModel, track: Track?, playlistTrack: Track?, page: NowPlayingPage, lyricList: LazyListState,
    onNeteaseLogin: () -> Unit, onClosePlaylist: () -> Unit, modifier: Modifier,
    controls: LyricControlsInsets = LyricControlsInsets(),
) {
    AnimatedContent(page, modifier.fillMaxWidth().clipToBounds(), transitionSpec = {
        fadeIn(tween(190)) togetherWith fadeOut(tween(150))
    }, label = "Player panel") { visible ->
        when (visible) {
            NowPlayingPage.Lyrics -> LyricsPanel(model, track, lyricList, controls)
            NowPlayingPage.Comments -> SongCommentsColumn(model, track, onNeteaseLogin, active = visible == page)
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

private fun Track.albumDestination(): CatalogEntry? {
    val provider = playbackProvider ?: return null
    if (album.isBlank()) return null
    val remote = albumMid?.takeIf { provider == MusicProvider.QQ }
    val key = remote?.hashCode()?.toLong() ?: albumId?.takeIf { it > 0 }
        ?: providerToken?.toLongOrNull()?.takeIf { provider == MusicProvider.Kugou && it > 0 } ?: return null
    return CatalogEntry(key, album, artist, artwork, CatalogKind.Albums, provider, remoteKey = remote)
}

@Composable
private fun PlayerArtwork(
    track: Track?, size: Dp, playing: Boolean, pausedScale: Float = .74f,
    continuous: Boolean = false, openCollection: ((CatalogEntry) -> Unit)? = null, tag: String? = null,
) {
    if (track == null || size <= 0.dp) return
    val scale by animateFloatAsState(if (playing) 1f else pausedScale,
        if (ValueAnimator.areAnimatorsEnabled()) tween(if (continuous) 350 else 480) else snap(), label = "Paused cover scale")
    val radius = if (continuous) (size * (18f / 340)).coerceIn(6.dp, 18.dp) else 12.dp
    val shape = ContinuousArtworkShape(radius)
    val shadow = if (continuous) 24.dp else if (playing) 26.dp else 14.dp
    val album = track.albumDestination()
    val action = if (album == null || openCollection == null) Modifier else Modifier.clip(shape)
        .clickable(role = Role.Button, onClickLabel = "打开专辑：${album.title}") { openCollection(album) }
    PlayerCoverImage(track, Modifier.size(size * scale)
        .then(if (tag != null) Modifier.testTag(tag) else Modifier).then(action), radius, 768, continuous = true, shadow = shadow)
}

@Composable
private fun PlayerTrackInfo(
    model: CodaModel, track: Track?, modifier: Modifier, plan: PlayerMetadataPlan, addSelected: Boolean,
    onAdd: () -> Unit, split: Boolean = false,
    openCollection: ((CatalogEntry) -> Unit)? = null,
) {
    Row(modifier.heightIn(min = plan.height), verticalAlignment = Alignment.CenterVertically) {
        if (track != null && plan.artworkSize > 0.dp) {
            val album = track.albumDestination()
            val open = if (album == null || openCollection == null) Modifier else Modifier.clip(ContinuousArtworkShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "打开专辑：${album.title}") { openCollection(album) }
            PlayerCoverImage(track, Modifier.size(plan.artworkSize).testTag("portraitSmallArtwork").then(open),
                12.dp, 768, continuous = true)
            Spacer(Modifier.width(plan.artworkGap))
        }
        Column(Modifier.weight(1f).clipToBounds().testTag("immersiveTrackMetadata"),
            verticalArrangement = Arrangement.spacedBy(if (split) 4.dp else 2.dp)) {
            PlayerTrackText(model, track, split, openCollection)
        }
        if (track != null) {
            Spacer(Modifier.width(plan.actionGap))
            Row(horizontalArrangement = Arrangement.spacedBy(plan.actionGap)) {
                if (track.libraryProvider != null) {
                    PlayerButton(PlayerIcons.PlaylistAdd, "添加到歌单", selected = addSelected, glyph = 22.dp, onClick = onAdd)
                }
                val liked = model.favorites.any { it.id == track.id }
                PlayerButton(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    if (liked) "取消收藏" else "收藏", tint = if (liked) CodaRed else Color.White,
                    glyph = 22.dp, onClick = { model.favorite(track) })
                PlayerTrackMenu(model, track, tint = Color.White.copy(alpha = .88f))
            }
        }
    }
}

@Composable
private fun PlayerTrackText(model: CodaModel, track: Track?, split: Boolean, openCollection: ((CatalogEntry) -> Unit)?) {
    Text(track?.title ?: "未在播放", fontSize = if (split) 17.sp else 20.sp,
        lineHeight = if (split) 22.sp else 25.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (track != null) {
        val subtitle = remember(track, model.playingPreview, openCollection) {
            buildAnnotatedString {
                if (track.artists.isEmpty()) append(track.artist)
                else track.artists.forEachIndexed { index, artist ->
                    if (index > 0) append(" / ")
                    val provider = track.playbackProvider
                    val remote = artist.mid?.takeIf { provider == MusicProvider.QQ }
                    val id = remote?.hashCode()?.toLong() ?: artist.id
                    if (id != 0L && provider != null && openCollection != null) {
                        val entry = CatalogEntry(id, artist.name, "", null, CatalogKind.Artists,
                            provider, remoteKey = remote)
                        withLink(LinkAnnotation.Clickable(
                            "artist/$id",
                            styles = TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.None)),
                            linkInteractionListener = { openCollection(entry) },
                        )) {
                            append(artist.name)
                        }
                    } else append(artist.name)
                }
                if (model.playingPreview) {
                    if (length > 0) append(" · ")
                    append("试听片段")
                }
            }
        }
        if (subtitle.isNotEmpty()) Text(subtitle, fontSize = if (split) 15.sp else 20.sp, lineHeight = if (split) 20.sp else 25.sp,
            color = Color.White.copy(alpha = .62f), letterSpacing = 0.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun PlayerTrackMenu(model: CodaModel, track: Track, tint: Color = Color.White) {
    val openQQSong = LocalOpenQQSong.current
    var menu by remember(track.id) { mutableStateOf(false) }
    var similar by remember(track.id) { mutableStateOf(false) }
    var manualLyrics by remember(track.id) { mutableStateOf(false) }
    if (similar) SimilarSongsDialog(track, model) { similar = false }
    if (manualLyrics) ManualLyricsDialog(model, track) { manualLyrics = false }
    var sourcePicker by remember(track.id) { mutableStateOf<Boolean?>(null) }
    sourcePicker?.let { platforms ->
        PlaybackSourcePicker(model.playbackSources, track, model.playbackQuality, platforms,
            PlaybackPreference(model.audioQuality, model.alwaysHighestQuality)) { sourcePicker = null }
    }
    val lyricState = model.lyricsStore.forTrack(track)
    val lyricLines = lyricState.document?.lines.orEmpty()
    val report = rememberCodaToast()
    val importLyrics = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        model.lyricFiles.import(track, uri, report)
    }
    var section by remember(track.id) { mutableStateOf(PlayerMenu.Actions) }
    Box {
        PlayerButton(PlayerIcons.More, PlayerMenu.Actions.title, selected = menu, tint = tint) {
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
                    if (track.libraryProvider == MusicProvider.Netease) {
                        CodaMenuItem("相似歌曲") { menu = false; similar = true }
                    } else if (track.libraryProvider == MusicProvider.QQ) {
                        CodaMenuItem("歌曲相关内容") { menu = false; openQQSong(track) }
                    }
                    if (model.personalFmPlaying && track.libraryProvider == MusicProvider.Netease) {
                        CodaMenuItem("不喜欢这首歌", destructive = true) { menu = false; model.trashRadioSong() }
                    }
                    if (track.localUri == null && track.playbackProvider != null) {
                        CodaMenuItem("播放平台", icon = disclosure, subtitle = model.playbackQuality.resource?.platform?.label) {
                            menu = false
                            sourcePicker = true
                        }
                        CodaMenuItem("音源优选", icon = disclosure) {
                            menu = false
                            sourcePicker = false
                        }
                    }
                    CodaMenuItem(PlayerMenu.LyricSource.title, icon = disclosure, subtitle = lyricState.subtitle) {
                        section = PlayerMenu.LyricSource
                    }
                    CodaMenuItem(PlayerMenu.LyricTiming.title, icon = disclosure, enabled = lyricLines.isNotEmpty()) {
                        section = PlayerMenu.LyricTiming
                    }
                    if (lyricLines.any { !it.translation.isNullOrBlank() }) {
                        CodaMenuItem(if (model.showTranslation) "隐藏歌词翻译" else "显示歌词翻译") {
                            model.changeLyricTranslation(!model.showTranslation)
                            menu = false
                        }
                    }
                    if (lyricLines.any { !it.romanization.isNullOrBlank() }) {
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
                    val source = lyricState.selection
                    if (source != null || lyricState.status == LyricStatus.Loading || lyricState.message != null) {
                        Text(lyricState.message ?: if (source == null) "正在检索歌词" else lyricState.subtitle,
                            Modifier.padding(horizontal = 12.dp, vertical = 7.dp), fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val localSources = if (track.localUri == null) emptyList() else listOf(LyricSource.Embedded, LyricSource.Sidecar)
                    val imported by produceState(false, track.id) { value = model.lyricFiles.hasImport(track) }
                    val sources = listOf(LyricSource.Automatic) + localSources + LyricSource.online +
                        listOf(LyricSource.Imported).filter { imported || lyricState.choice.source == it }
                    for (provider in sources) {
                        CodaMenuItem(provider.label, selected = provider == lyricState.choice.source && lyricState.choice.recording == null) {
                            menu = false
                            model.lyricsStore.select(track, provider)
                        }
                    }
                    CodaMenuDivider()
                    CodaMenuItem(if (lyricState.choice.source == LyricSource.Automatic) "重新优选" else "刷新所选歌词") {
                        menu = false
                        model.lyricsStore.refresh(track)
                    }
                    CodaMenuItem("手动匹配") { menu = false; manualLyrics = true }
                    CodaMenuItem("导入歌词") { menu = false; importLyrics.launch(arrayOf("*/*")) }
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
    val provider = track.libraryProvider ?: return
    var query by rememberSaveable(track.id) { mutableStateOf("") }
    var creating by rememberSaveable(track.id) { mutableStateOf(false) }
    var qqSignIn by rememberSaveable(track.id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val nickname = model.profileNickname(provider)
    val ready = if (provider == MusicProvider.Netease) model.cloudPlaylistsReady else model.providerAccounts[provider]?.playlists?.isNotEmpty() == true
    val refresh = { if (provider == MusicProvider.Netease) model.refreshCloudPlaylists() else model.refreshProviderAccount(provider) }
    LaunchedEffect(nickname, provider) {
        if (nickname != null && !ready) refresh()
        if (nickname != null) qqSignIn = false
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("添加到歌单", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            PlayerButton(Icons.Default.Close, "关闭添加歌单", onClick = close)
        }
        if (nickname == null) {
            TextButton(onClick = { if (provider == MusicProvider.Netease) onNeteaseLogin() else qqSignIn = true }) {
                Text("登录${provider.label}")
            }
        } else {
            SearchField(query, { query = it }, "搜索歌单", { focus.clearFocus() }, capsule = true)
            val playlists = model.accountPlaylists(provider).filter { it.owned && !it.likedList && it.title.contains(query.trim(), true) }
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
                        ready -> MutedText(if (query.isBlank()) "暂无可编辑歌单" else "没有找到匹配的歌单")
                        model.loginWorking -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else -> TextButton(onClick = refresh) { Text("重新加载歌单") }
                    }
                }
            }
            if (model.cloudLibraryUpdating) LinearProgressIndicator(Modifier.fillMaxWidth())
            model.cloudLibraryStatus?.let { MutedText(it) }
        }
    }
    if (creating && nickname != null) CreateCloudPlaylistDialog(model, provider) { creating = false }
    if (qqSignIn && nickname == null) AccountSignInDialog(model, provider) {
        model.cancelAccountSignIn(provider)
        qqSignIn = false
    }
}

@Composable
private fun PlayerPlaybackControls(
    model: CodaModel, qualityMenu: Boolean, onQualityMenuChange: (Boolean) -> Unit, compact: Boolean, showVolume: Boolean,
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

@Composable
private fun PlayerUtilityBar(
    model: CodaModel, page: NowPlayingPage, select: (NowPlayingPage) -> Unit, allowsCover: Boolean,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { AudioOutputButton(enabled = enabled) }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayerButton(PlayerIcons.Comments, "歌曲评论", selected = page == NowPlayingPage.Comments,
                enabled = enabled && model.current != null, glyph = 20.dp) { select(NowPlayingPage.Comments) }
            PlayerButton(Icons.AutoMirrored.Filled.List, "待播队列", selected = page == NowPlayingPage.Queue,
                enabled = enabled, glyph = 20.dp) { select(NowPlayingPage.Queue) }
            PlayerButton(PlayerIcons.Lyrics, if (page == NowPlayingPage.Lyrics && allowsCover) "显示封面" else "显示歌词",
                selected = page == NowPlayingPage.Lyrics, enabled = enabled, glyph = 20.dp) { select(NowPlayingPage.Lyrics) }
        }
    }
}

@Composable
private fun LyricAnnotationButtons(model: CodaModel, visible: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        if (visible) {
            val lines = model.lyricsStore.forTrack(model.current).document?.lines.orEmpty()
            val hasRomanization = remember(lines) { lines.any { !it.romanization.isNullOrBlank() } }
            val hasTranslation = remember(lines) { lines.any { !it.translation.isNullOrBlank() } }
            if (hasRomanization) PlayerButton(PlayerIcons.Romanization, "罗马音", selected = model.showRomanization, enabled = enabled) {
                model.changeLyricRomanization(!model.showRomanization)
            }
            if (hasTranslation) PlayerButton(PlayerIcons.Translation, "歌词翻译", selected = model.showTranslation, enabled = enabled) {
                model.changeLyricTranslation(!model.showTranslation)
            }
        }
    }
}

@Composable
private fun PlayerScrubber(
    model: CodaModel, qualityMenu: Boolean, onQualityMenuChange: (Boolean) -> Unit,
    metrics: PlayerControlMetrics? = null, enabled: Boolean = true,
) {
    PlaybackProgress(model, rowHeight = metrics?.progressHeight ?: 44.dp, enabled = enabled) {
        NowPlayingQualityControl(model, qualityMenu, onQualityMenuChange, Modifier.align(Alignment.BottomCenter).width(148.dp), enabled)
    }
}

@Composable
internal fun PlaybackProgress(
    model: CodaModel, modifier: Modifier = Modifier, tint: Color = Color.White,
    rowHeight: Dp = 44.dp, docked: Boolean = false, enabled: Boolean = true,
    center: @Composable BoxScope.() -> Unit = {},
) {
    val track = model.current
    val trackId = track?.id
    val duration = model.duration.takeIf { it > 0 } ?: track?.duration ?: 0L
    val position = model.position.coerceIn(0L, duration.coerceAtLeast(0))
    var scrub by remember(trackId, duration) { mutableStateOf<Float?>(null) }
    val elapsed = scrub?.let { (it * duration).toLong() } ?: position
    val fraction = scrub ?: if (duration > 0L) position.toFloat() / duration else 0f
    val slider: @Composable (Modifier) -> Unit = { rail ->
        key(trackId, duration) {
            ProgressSlider(fraction, { scrub = it }, {
                if (model.current?.id == trackId) scrub?.let { model.seek((it * duration).toLong()) }
                scrub = null
            }, { scrub = null }, rail, tint, enabled && trackId != null && duration > 0L)
        }
    }
    val labels: @Composable (Modifier) -> Unit = { labelModifier ->
        val secondary = tint.copy(alpha = .55f)
        val digits = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
        Row(labelModifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(timeText(elapsed), fontSize = 13.sp, lineHeight = 15.sp, color = secondary, style = digits, maxLines = 1)
            Text("−" + timeText((duration - elapsed).coerceAtLeast(0)), fontSize = 13.sp, lineHeight = 15.sp,
                color = secondary, style = digits, maxLines = 1)
        }
    }
    Box(modifier.fillMaxWidth().height(rowHeight)
        .then(if (docked && track == null) Modifier.graphicsLayer { alpha = .4f } else Modifier)) {
        if (docked) {
            // Align the rail and the clock with the centers of the dock title and artist lines.
            slider(Modifier.align(Alignment.Center).offset(y = (-9.5).dp))
            labels(Modifier.align(Alignment.Center).offset(y = 10.5.dp))
        } else {
            Column(Modifier.align(Alignment.Center).wrapContentHeight(unbounded = true).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                slider(Modifier)
                labels(Modifier)
            }
            center()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProgressSlider(
    value: Float, change: (Float) -> Unit, finish: () -> Unit, cancel: () -> Unit,
    modifier: Modifier, tint: Color, enabled: Boolean,
) {
    val interactions = remember { MutableInteractionSource() }
    val dragging by interactions.collectIsDraggedAsState()
    val hovering by interactions.collectIsHoveredAsState()
    val activeCancel by rememberUpdatedState(cancel)
    LaunchedEffect(interactions) {
        interactions.interactions.collect { if (it is androidx.compose.foundation.interaction.DragInteraction.Cancel) activeCancel() }
    }
    val diameter by animateDpAsState(if (dragging) 13.dp else 11.dp, spring(dampingRatio = .72f), label = "Progress thumb")
    Slider(value = value, onValueChange = change, onValueChangeFinished = finish,
        enabled = enabled, interactionSource = interactions,
        modifier = modifier.fillMaxWidth().height(24.dp).hoverable(interactions, enabled)
            .semantics { contentDescription = "播放进度" },
        thumb = { Spacer(Modifier.size(0.dp)) },
        track = {
            BoxWithConstraints(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.CenterStart) {
                val length = maxWidth
                Box(Modifier.fillMaxWidth().height(5.dp).background(tint.copy(alpha = .25f), CircleShape)) {
                    if (value > 0f) Spacer(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0f, 1f)).background(tint, CircleShape))
                }
                if (enabled && (dragging || hovering)) {
                    Spacer(Modifier.offset(x = length * value - diameter / 2).size(diameter)
                        .shadow(2.dp, CircleShape, ambientColor = Color.Black.copy(alpha = .3f),
                            spotColor = Color.Black.copy(alpha = .3f))
                        .background(Color.White, CircleShape))
                }
            }
        })
}

@Composable
private fun PlayerTransport(
    model: CodaModel, compact: Boolean, metrics: PlayerControlMetrics? = null, enabled: Boolean = true,
) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val height = metrics?.transportHeight ?: if (compact) 54.dp else 76.dp
    val glyphScale = if (metrics == null) 1f else minOf(1f, maxWidth / 280.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = height),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        val cell = if (metrics == null) Modifier else Modifier.weight(1f).height(height)
        val fm = model.personalFmPlaying
        val trash = fm && model.current?.libraryProvider == MusicProvider.Netease
        PlayerButton(if (trash) SettingsIcons.Remove else PlayerIcons.Shuffle, if (trash) "不喜欢" else "随机播放",
            selected = model.shuffle && !fm, enabled = enabled && (!fm || trash),
            modifier = cell, glyph = if (metrics == null) 21.dp else 17.dp * glyphScale,
            onClick = if (trash) model::trashRadioSong else model::toggleShuffle)
        val skipGlyph = if (metrics == null) 32.dp else 28.dp * glyphScale
        IconButton(onClick = model::previous, enabled = enabled && !fm, modifier = cell) {
            Icon(PlayerIcons.Previous, "上一首", Modifier.size(skipGlyph))
        }
        IconButton(onClick = model::togglePlay, enabled = enabled,
            modifier = if (metrics == null) Modifier.size(if (compact) 54.dp else 64.dp) else cell) {
            if (model.buffering) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 2.5.dp)
            else PlaybackGlyph(model.playing,
                if (metrics != null) (40 * glyphScale).roundToInt() else if (compact) 38 else 46, LocalContentColor.current)
        }
        IconButton(onClick = model::next, enabled = enabled, modifier = cell) { Icon(PlayerIcons.Next, "下一首", Modifier.size(skipGlyph)) }
        Box(cell, contentAlignment = Alignment.Center) {
            PlayerButton(PlayerIcons.Repeat, when (model.repeatMode) {
                Player.REPEAT_MODE_ONE -> "单曲循环"
                Player.REPEAT_MODE_ALL -> "列表循环"
                else -> "顺序播放"
            }, selected = model.repeatMode != Player.REPEAT_MODE_OFF && !fm, enabled = enabled && !fm,
                glyph = if (metrics == null) 21.dp else 17.dp * glyphScale, onClick = model::cycleRepeat)
            if (model.repeatMode == Player.REPEAT_MODE_ONE) Text("1", fontSize = 9.sp)
        }
    }
}

@Composable
private fun PlayerButton(
    icon: ImageVector, label: String, selected: Boolean = false, tint: Color = Color.White, enabled: Boolean = true,
    modifier: Modifier = Modifier, glyph: Dp = 21.dp,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(PlayerMetadataPlan.ActionSize).semantics {
        if (selected) this.selected = true
    }) {
        Box(Modifier.size(38.dp).background(if (selected) Color.White.copy(alpha = .16f) else Color.Transparent,
            ContinuousArtworkShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(glyph), tint = tint.copy(alpha = if (enabled) 1f else .4f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSlider(
    value: Float, change: (Float) -> Unit, finished: () -> Unit, label: String, thickness: Dp, enabled: Boolean = true,
    tint: Color = Color.White, height: Dp = 30.dp,
) {
    Slider(value = value, onValueChange = change, onValueChangeFinished = finished, enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(height).semantics { contentDescription = label },
        thumb = { Spacer(Modifier.size(1.dp, 8.dp)) }, track = {
            Box(Modifier.fillMaxWidth().height(thickness).background(tint.copy(alpha = .28f), CircleShape)) {
                Spacer(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0f, 1f)).background(tint, CircleShape))
            }
        })
}

@Composable
internal fun AudioOutputButton(iconOnly: Boolean = false, enabled: Boolean = true) {
    val context = LocalContext.current
    val canSwitch = Build.VERSION.SDK_INT >= 34
    val label = if (canSwitch) "音频输出" else "媒体音量"
    val showOutput: () -> Unit = {
        val opened = if (Build.VERSION.SDK_INT >= 34) {
            runCatching { MediaRouter2.getInstance(context).showSystemOutputSwitcher() }.getOrDefault(false)
        } else false
        if (!opened) context.getSystemService(AudioManager::class.java)
            ?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
    }
    if (iconOnly) {
        IconButton(onClick = showOutput, enabled = enabled, modifier = Modifier.size(44.dp)) {
            Icon(PlayerIcons.Volume, label, Modifier.size(20.dp))
        }
    } else {
        TextButton(onClick = showOutput, enabled = enabled, contentPadding = PaddingValues(horizontal = 2.dp)) {
            Icon(PlayerIcons.Volume, null, Modifier.size(16.dp), tint = Color.White.copy(alpha = .7f))
            Text(label, Modifier.padding(start = 5.dp), fontSize = 11.sp, color = Color.White.copy(alpha = .7f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlayerVolume(thickness: Dp = 6.dp, sliderHeight: Dp = 30.dp, enabled: Boolean = true) {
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
        Icon(PlayerIcons.Volume, null, Modifier.size(13.dp), tint = Color.White.copy(alpha = .60f))
        Box(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            PlayerSlider((level.toFloat() / max.coerceAtLeast(1)).coerceIn(0f, 1f), {
                val next = (it * max).roundToInt()
                if (next != level) {
                    audio.setStreamVolume(stream, next, 0)
                    level = audio.getStreamVolume(stream)
                }
            }, {}, "媒体音量", thickness = thickness, enabled = enabled && max > 0 && !audio.isVolumeFixed, height = sliderHeight)
        }
        Icon(PlayerIcons.Volume, null, Modifier.size(19.dp), tint = Color.White.copy(alpha = .65f))
    }
}
