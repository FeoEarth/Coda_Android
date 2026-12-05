package org.feoearth.coda

import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.work.WorkInfo
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

internal val LocalPhoneTabVisible = compositionLocalOf { true }
internal val LocalOpenQQSong = compositionLocalOf<(Track) -> Unit> { {} }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun CodaScreen(model: CodaModel, pendingSearch: String?, consumeSearch: () -> Unit) {
    var navigation by rememberSaveable { mutableStateOf(PhoneNavigation()) }
    val route = navigation.current
    val tab = route.tab
    val page = route.page
    var query by rememberSaveable { mutableStateOf("") }
    var searchTab by rememberSaveable { mutableStateOf(SearchTab.All) }
    var focusSidebarSearch by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var accountProvider by rememberSaveable { mutableStateOf<MusicProvider?>(null) }
    val provider = model.pageProvider
    var navigationProvider by rememberSaveable { mutableStateOf(provider) }
    var navigationAccountRevision by rememberSaveable { mutableStateOf(model.accountNavigationRevision) }
    LaunchedEffect(provider, model.accountNavigationRevision) {
        if (navigationProvider != provider || navigationAccountRevision != model.accountNavigationRevision) {
            navigation = navigation.copy(destinations = emptyMap())
            searchTab = SearchTab.All
            navigationProvider = provider
            navigationAccountRevision = model.accountNavigationRevision
        }
    }
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    val toastScope = rememberCoroutineScope()
    val pageStates = rememberSaveableStateHolder()
    val detailSchemes = remember { mutableStateMapOf<String, Boolean>() }
    var savedCollectionKeys by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val collectionKeys = remember(navigation.destinations) { navigation.destinations.values.flatMap { it.collectionStateKeys } }
    LaunchedEffect(collectionKeys) {
        (savedCollectionKeys - collectionKeys.toSet()).forEach {
            pageStates.removeState(it)
            detailSchemes.remove(it)
        }
        savedCollectionKeys = ArrayList(collectionKeys)
    }
    val mainPresentationsEnabled = model.onboarding.nextStep == null
    val playerScope = rememberCoroutineScope()
    val playerMotion = remember(playerScope) { PlayerSharedMotion(playerScope, expanded && mainPresentationsEnabled) }
    val playerTransition = rememberTransition(playerMotion.state, label = "Now playing")
    // Keep a seekable timeline even when the keyboard or settings hide the dock.
    playerTransition.animateFloat(transitionSpec = { tween(PlayerSharedDuration, easing = LinearEasing) },
        label = "Player timeline") { open -> if (open) 1f else 0f }
    val reducedPlayerMotion = rememberPlayerReduceMotion()
    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val displayedDark = if (showSettings) dark else route.collectionStateKey?.let(detailSchemes::get) ?: dark
    val dockColors = if (displayedDark) CodaNight else CodaDay
    val immersive = expanded || route.collection != null
    LaunchedEffect(activity, view, displayedDark, expanded) {
        activity?.window?.let { window ->
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = !displayedDark && !expanded
            bars.isAppearanceLightNavigationBars = !displayedDark && !expanded
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            } else {
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
            }
        }
    }
    DisposableEffect(view, expanded, model.stayAwake) {
        view.keepScreenOn = expanded && model.stayAwake
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(pendingSearch) {
        if (pendingSearch != null) {
            expanded = false
            showSettings = false
            focusSidebarSearch = false
            if (provider != MusicProvider.Netease) navigation = navigation.copy(destinations = emptyMap())
            navigation = navigation.replace(PhoneDestination(PhoneTab.Explore)).copy(tab = PhoneTab.Explore)
            model.selectProvider(MusicProvider.Netease)
            searchTab = SearchTab.All
            query = pendingSearch
            consumeSearch()
        }
    }
    if (page == PhonePage.LikedSongs) {
        val liked = model.profilePlaylists().firstOrNull(CatalogEntry::likedList)
        LaunchedEffect(route, liked) {
            if (liked != null && navigation.current == route) {
                navigation = navigation.replace(route.copy(page = null, collection = liked))
            }
        }
    }
    val homeAccount = model.homeAccountState(provider)
    LaunchedEffect(tab, page, route.exploreCategory, provider, homeAccount, model.subscriptionSessionVersion) {
        if (!provider.usesRecommendationHome && tab == PhoneTab.Home || page == PhonePage.Charts ||
            tab == PhoneTab.Explore && provider != MusicProvider.Netease) {
            model.loadCharts(provider)
        }
        if (provider.usesRecommendationHome) {
            val feed = when {
                page == PhonePage.Daily -> DiscoveryFeed.Daily
                page == PhonePage.Radio -> DiscoveryFeed.Radio
                page == PhonePage.Regional -> model.neteaseRegionFeed()
                page == PhonePage.Playlists || route.exploreCategory == "推荐歌单" ||
                    (page == null && tab == PhoneTab.Explore) -> DiscoveryFeed.Playlists
                page == PhonePage.LikedSuggestions || page == PhonePage.SongSuggestions -> null
                else -> page?.recommendation
            }
            if (feed != null && (feed !in setOf(DiscoveryFeed.Daily, DiscoveryFeed.Radio, DiscoveryFeed.Radios) ||
                    homeAccount == HomeAccountState.SignedIn)) model.loadDiscovery(feed)
            if (tab == PhoneTab.Explore && page == null && provider == MusicProvider.QQ) model.loadQQCategories()
        }
    }
    val hasProviderLikes = if (provider == MusicProvider.QQ) model.qqLikedIDs.isNotEmpty() else model.cloudLikedIDs.isNotEmpty()
    LaunchedEffect(provider, tab, page, homeAccount, hasProviderLikes, model.current?.id, model.subscriptionSessionVersion) {
        if (provider.usesRecommendationHome && tab == PhoneTab.Home &&
            (page == PhonePage.LikedSuggestions || page == PhonePage.SongSuggestions)) model.loadPersonalSuggestions()
    }
    val exploreRoot = tab == PhoneTab.Explore && route.depth == 0
    val keywordQuery = query.trim()
    var searchKeywords by remember(keywordQuery, provider) {
        mutableStateOf<Result<List<SearchKeyword>>?>(null)
    }
    var keywordsLoadedAt by remember(keywordQuery, provider) { mutableLongStateOf(0L) }
    LaunchedEffect(exploreRoot, keywordQuery, provider) {
        if (!exploreRoot) return@LaunchedEffect
        if (searchKeywords?.isSuccess == true && android.os.SystemClock.elapsedRealtime() - keywordsLoadedAt < 60_000L) {
            return@LaunchedEffect
        }
        if (keywordQuery.isNotBlank()) delay(240)
        searchKeywords = try {
            val words = withContext(Dispatchers.IO) { SearchKeywords.load(provider, keywordQuery) }
            keywordsLoadedAt = android.os.SystemClock.elapsedRealtime()
            Result.success(words)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            searchKeywords?.takeIf { it.isSuccess } ?: Result.failure(error)
        }
    }
    val searchScope = model.catalogSearch.provider
    val searchOrder = model.musicAccounts.directory.order
    LaunchedEffect(exploreRoot, query, searchTab, searchScope, searchOrder) {
        if (exploreRoot) {
            model.catalogSearch.invalidate(query)
            if (query.isNotBlank()) {
                delay(400)
                model.catalogSearch.search(query, searchTab.kind)
            }
        }
    }
    LaunchedEffect(model.playing, expanded) {
        while (model.playing || expanded) {
            model.updatePosition()
            delay(if (expanded) 200 else 500)
        }
    }
    LaunchedEffect(model.cloudLibraryStatus) { model.cloudLibraryStatus?.let { snackbar.showSnackbar(it) } }
    LaunchedEffect(model.playbackError) { model.playbackError?.let { snackbar.showSnackbar(it) } }
    LaunchedEffect(model.playbackNotice) {
        model.playbackNotice?.let {
            toastScope.launch { snackbar.showSnackbar(it) }
            model.dismissPlaybackNotice()
        }
    }
    LaunchedEffect(mainPresentationsEnabled) {
        if (mainPresentationsEnabled) model.checkForUpdatesAtStartup()
    }
    val uriHandler = LocalUriHandler.current
    val startupUpdate = model.startupUpdate
    LaunchedEffect(startupUpdate) {
        if (startupUpdate != null) {
            if (snackbar.showSnackbar("Coda ${startupUpdate.tag} 已发布", actionLabel = "查看",
                    duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                try {
                    uriHandler.openUri(startupUpdate.url)
                } catch (_: IllegalArgumentException) {
                    snackbar.showSnackbar("无法打开链接")
                }
            }
            model.dismissStartupUpdate(startupUpdate)
        }
    }

    val back = {
        when {
            expanded -> expanded = false
            playerMotion.moving -> Unit
            showSettings -> showSettings = false
            route.isSidebarRoot -> {
                focus.clearFocus()
                focusSidebarSearch = false
                navigation = navigation.openSidebar(PhoneDestination(PhoneTab.Home), sidebarTabKey(PhoneTab.Home))
            }
            route.depth > 0 -> {
                focus.clearFocus()
                navigation = navigation.replace(route.parent())
            }
            tab == PhoneTab.Explore && query.isNotEmpty() -> { query = ""; focus.clearFocus() }
            else -> navigation = navigation.select(PhoneTab.Home)
        }
    }
    BackHandler(immersive || playerMotion.moving || showSettings || route.depth > 0 || tab != PhoneTab.Home, onBack = back)
    val openAccount = { accountProvider = provider }
    val resetNavigation = { navigation = navigation.copy(destinations = emptyMap()) }
    val openCollection: (CatalogEntry) -> Unit = { entry ->
        focus.clearFocus()
        navigation = navigation.replace(navigation.current.copy(collection = entry, ancestors = null, artistSection = null))
    }
    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val dockInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    val selectTab: (PhoneTab) -> Unit = {
        focus.clearFocus()
        showSettings = false
        focusSidebarSearch = false
        navigation = navigation.select(it)
    }
    val dragToTab: (PhoneTab) -> Unit = {
        val next = navigation.select(it, popToRootOnReselect = false)
        if (navigation != next) {
            focus.clearFocus()
            showSettings = false
            focusSidebarSearch = false
            navigation = next
        }
    }
    val selectProvider: (MusicProvider?) -> Unit = {
        if (provider != it) navigation = navigation.copy(destinations = emptyMap())
        if (provider != it) searchTab = SearchTab.All
        focusSidebarSearch = false
        model.selectProvider(it)
        navigationProvider = model.pageProvider
    }
    val openSettings = {
        focus.clearFocus()
        focusSidebarSearch = false
        showSettings = true
    }
    val closeSettings = { showSettings = false }
    val openSettingsDownloads = {
        closeSettings()
        focus.clearFocus()
        val downloads = PhoneDestination(PhoneTab.Library, PhonePage.Downloads)
        navigation = navigation.replace(downloads).copy(tab = downloads.tab)
    }
    val openQQSong: (Track) -> Unit = { track ->
        val origin = navigation.current
        val mid = track.id.removePrefix("qq:")
        if (origin.qqSong?.mid != mid || origin.collection != null) {
            expanded = false
            focus.clearFocus()
            navigation = navigation.replace(PhoneDestination(origin.tab,
                qqSong = QQSongDestination(mid, track.providerSongID?.toLongOrNull(), origin)))
        }
    }
    val glass = LocalGlassController.current
    LaunchedEffect(route, expanded, keyboardVisible, showSettings, mainPresentationsEnabled) { glass?.pauseAssessment() }
    CompositionLocalProvider(LocalOpenQQSong provides openQQSong, LocalCodaToasts provides snackbar) {
        CodaMenuHost(Modifier.fillMaxSize(), captureContents = false) {
            val layoutDirection = LocalLayoutDirection.current
            val safeInsets = dockInsets.asPaddingValues()
            val safeWidth = maxWidth - safeInsets.calculateLeftPadding(layoutDirection) - safeInsets.calculateRightPadding(layoutDirection)
            val tablet = TabletBrowseLayout.forWindow(safeWidth, maxHeight)
            val sidebar = tablet != null
            val playerInsets = WindowInsets.safeDrawing.asPaddingValues()
            val playerWidth = (maxWidth - playerInsets.calculateLeftPadding(layoutDirection) -
                playerInsets.calculateRightPadding(layoutDirection)).coerceAtLeast(0.dp)
            val playerHeight = (maxHeight - playerInsets.calculateTopPadding() - playerInsets.calculateBottomPadding()).coerceAtLeast(0.dp)
            val configuration = LocalConfiguration.current
            val playerLayout = NowPlayingLayout.forWindow(playerWidth, playerHeight, configuration.smallestScreenWidthDp >= 600)
            val pc = remember(activity) { activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PC) == true }
            val desktopWindow = pc || (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK ||
                (activity?.isInMultiWindowMode == true && playerWidth >= 960.dp && playerWidth > playerHeight)
            val style = PlayerMotionStyle.forWindow(playerLayout, playerWidth, playerHeight, desktopWindow)
            SideEffect { playerMotion.style = style }
            val inlineSettings = sidebar && showSettings && mainPresentationsEnabled
            val openPlayer = { if (model.current != null) expanded = true }
            val playerExpanded = expanded && mainPresentationsEnabled
            val browseGlass = LocalGlassScene.current
            val playerGlass = rememberGlassScene()
            val chromeAvailable = mainPresentationsEnabled && (!showSettings || sidebar)
            val dockAvailable = chromeAvailable && !keyboardVisible
            val window = LocalWindowInfo.current.containerSize
            val dock = playerMotion.dock?.takeIf { dockAvailable && it.fits(window) }
            val landing = with(LocalDensity.current) {
                if (style.artworkMoves && dock != null) minOf(22.dp.toPx(), (window.height - dock.bounds.bottom).coerceAtLeast(0f)) else 0f
            }
            LaunchedEffect(playerExpanded, reducedPlayerMotion) {
                playerMotion.request(playerExpanded, reducedPlayerMotion, landing)
            }
            val chromeCanSample = chromeAvailable && (!keyboardVisible || sidebar || codaMenuIsOpen() || snackbar.currentSnackbarData != null)
            val captureChrome = remember(playerMotion, playerExpanded, chromeCanSample) {
                { chromeCanSample && (!playerExpanded || playerMotion.moving || !playerMotion.state.currentState) }
            }
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                val sharedScope = this
                val shared = remember(sharedScope, playerTransition, playerMotion, sidebar, dockAvailable, style, window) {
                    PlayerSharedLayout(sharedScope, playerTransition, playerMotion, sidebar, dockAvailable, style)
                }
                CompositionLocalProvider(
                    LocalGlassSampling provides captureChrome,
                    LocalGlassMetricsVisible provides (chromeAvailable && !playerExpanded && !playerMotion.moving),
                ) {
                    Scaffold(
                        modifier = if (expanded) Modifier.clearAndSetSemantics {} else Modifier,
                        containerColor = dockColors.background,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            if (!keyboardVisible) MaterialTheme(colorScheme = dockColors) {
                                if (tablet != null) {
                                    TabletPlayerDock(model, dockInsets, tablet, openPlayer, shared)
                                } else {
                                    PhoneDock(model, dockInsets, tab, onTab = selectTab, onDragTab = dragToTab,
                                        openPlayer = openPlayer, shared = shared)
                                }
                            }
                        },
                    ) { padding ->
                        val direction = if (layoutDirection == LayoutDirection.Ltr) 1 else -1
                        // The dock's measured height includes the system inset. Reserve it once in the content area.
                        val bottom = (padding.calculateBottomPadding() - safeInsets.calculateBottomPadding())
                            .coerceAtLeast(0.dp)
                        Box(Modifier.fillMaxSize().windowInsetsPadding(dockInsets).graphicsLayer {
                            val progress = if (!reducedPlayerMotion && style.artworkMoves) playerMotion.frame.open else 0f
                            scaleX = 1f - .055f * progress
                            scaleY = scaleX
                            translationY = 9.dp.toPx() * progress
                        }) {
                            Row(Modifier.fillMaxSize().glassSource(chromeAvailable).background(dockColors.background)) {
                                if (tablet != null) Spacer(Modifier.width(tablet.detailStart))
                                val settings: (@Composable () -> Unit)? = if (inlineSettings) {
                                    {
                                        AppSettings(model, wide = true, selectProvider, manageAccount = { accountProvider = it },
                                            openDownloads = openSettingsDownloads, dismiss = closeSettings, bottom = bottom, backEnabled = !expanded)
                                    }
                                } else null
                                RetainedPhoneTabs(tab, Modifier.weight(1f).fillMaxHeight(), settings, slide = !sidebar && !reducedPlayerMotion) { mountedTab ->
                                    val destination = navigation.destination(mountedTab)
                                    val selected = mountedTab == tab && !inlineSettings
                                    val routeTransition = updateTransition(destination, label = "Page navigation")
                                    if (selected) {
                                        val outgoing = routeTransition.currentState
                                        val keepCollections = remember(navigation.destinations, outgoing) {
                                            navigation.destinations.values.flatMap { it.collections }.toSet() + outgoing.collections
                                        }
                                        LaunchedEffect(keepCollections) { model.retainCollections(keepCollections) }
                                    }
                                    routeTransition.AnimatedContent(Modifier.fillMaxSize(), transitionSpec = {
                                        if (!selected) {
                                            EnterTransition.None togetherWith ExitTransition.None
                                        } else if (targetState.depth > initialState.depth) {
                                            slideInHorizontally(tween(285)) { it * direction } togetherWith
                                                slideOutHorizontally(tween(285)) { -it * direction / 4 }
                                        } else {
                                            (slideInHorizontally(tween(265)) { -it * direction / 4 } togetherWith
                                                slideOutHorizontally(tween(265)) { it * direction }).apply { targetContentZIndex = -1f }
                                        }
                                    }, contentKey = { it.collectionStateKey ?: it.pageStateKey }) { destination ->
                                        val entry = destination.collection
                                        val current = selected && destination == route
                                        val semanticVisibility = if (current) Modifier else Modifier.clearAndSetSemantics {}
                                        if (entry != null) {
                                            val section = destination.visibleArtistSection
                                            val origin = when {
                                                section != null -> entry.title
                                                destination.artistSection != null && destination.ancestors?.lastOrNull()
                                                    ?.matches(destination.artistSection.artist) == true -> destination.artistSection.section.title
                                                else -> destination.ancestors?.lastOrNull()?.title ?: destination.pageTitle ?: destination.tab.title
                                            }
                                            val stateKey = requireNotNull(destination.collectionStateKey)
                                            pageStates.SaveableStateProvider(stateKey) {
                                                CollectionScreen(model, entry, section, semanticVisibility.fillMaxSize(), bottom, sidebar, origin, back,
                                                    onColorScheme = { detailSchemes[stateKey] = it }, current = current,
                                                    onAccount = openAccount, onDeleted = { navigation = navigation.remove(it) },
                                                    openRelated = { related ->
                                                        focus.clearFocus()
                                                        navigation = navigation.replace(destination.openRelated(related))
                                                    }, openSection = {
                                                        focus.clearFocus()
                                                        navigation = navigation.replace(destination.copy(artistSection = ArtistSectionDestination(entry, it)))
                                                    }, showBack = !sidebar || !destination.isSidebarRoot, replacePlatform = { replacement ->
                                                        focus.clearFocus()
                                                        navigation = navigation.replace(destination.copy(collection = replacement, artistSection = null))
                                                    })
                                            }
                                        } else if (destination.qqSong != null) {
                                            QQRelatedSongPage(destination.qqSong, model, bottom, sidebar,
                                                semanticVisibility.fillMaxSize().statusBarsPadding(), back,
                                                open = { related -> navigation = navigation.replace(destination.openRelated(related)) })
                                        } else Box(semanticVisibility.fillMaxSize().background(MaterialTheme.colorScheme.background)
                                            .statusBarsPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                                            PhonePages(model, pageStates, destination, query, searchTab, bottom, sidebar, searchKeywords,
                                                onPage = {
                                                    focus.clearFocus()
                                                    navigation = navigation.replace(destination.copy(page = it, exploreCategory = null))
                                                }, onExploreCategory = {
                                                    focus.clearFocus()
                                                    navigation = navigation.replace(destination.copy(page = PhonePage.ExploreCategory, exploreCategory = it))
                                                }, onCollection = openCollection, onBack = back,
                                                onQuery = { query = it }, onSearchTab = { searchTab = it }, onSubmit = { keyword ->
                                                    focus.clearFocus()
                                                    query = keyword
                                                    if (keyword.isNotBlank()) {
                                                        model.catalogSearch.search(keyword, searchTab.kind)
                                                    }
                                                }, onProvider = selectProvider, onAccount = openAccount, onSettings = openSettings,
                                                onSignOut = resetNavigation,
                                                searchFocus = if (current && focusSidebarSearch) ({ focusSidebarSearch = false }) else null)
                                        }
                                    }
                                }
                            }
                            if (tablet != null) {
                                TabletNavigation(model, route, settingsSelected = inlineSettings,
                                    onDestination = { destination, key ->
                                        focus.clearFocus()
                                        showSettings = false
                                        focusSidebarSearch = destination.tab == PhoneTab.Explore
                                        navigation = navigation.openSidebar(destination, key)
                                    },
                                    onProvider = { source -> closeSettings(); selectProvider(source) },
                                    onAccount = openAccount, onSettings = openSettings, onDeleted = { navigation = navigation.remove(it) },
                                    modifier = Modifier.width(tablet.detailStart).fillMaxHeight().statusBarsPadding().imePadding()
                                        .padding(start = TabletSidebarInset, end = TabletSidebarGap, top = 8.dp, bottom = 8.dp))
                            }
                        }
                    }
                }
                // Popups over the player sample its own background, leaving the
                // browse recording ready for the dock throughout the transition.
                CompositionLocalProvider(LocalGlassScene provides playerGlass) {
                    PlayerPresentation(model, playerExpanded, shared, landing, reducedPlayerMotion, reopen = openPlayer,
                        onNeteaseLogin = { accountProvider = MusicProvider.Netease }, openCollection = { entry ->
                            expanded = false
                            openCollection(entry)
                        }) { expanded = false }
                }
                if (shared.movesCoverFromDock) {
                    model.current?.let { track ->
                        PlayerCoverOverlay(track, shared.cover,
                            Modifier.renderInSharedTransitionScopeOverlay(zIndexInOverlay = 3f),
                            open = { playerMotion.frame.open }, sink = { playerMotion.frame.sink },
                            dockOrigin = { playerMotion.dock?.takeIf { it.fits(window) }?.bounds?.topLeft })
                    }
                }
                if (mainPresentationsEnabled) {
                    CompositionLocalProvider(LocalGlassScene provides if (playerExpanded) playerGlass else browseGlass) {
                        MaterialTheme(colorScheme = if (playerExpanded) CodaNight else dockColors) {
                            GlassToastHost(snackbar, Modifier.align(Alignment.TopCenter).statusBarsPadding()
                                .windowInsetsPadding(dockInsets.only(WindowInsetsSides.Horizontal)).padding(top = 8.dp))
                        }
                    }
                }
                if (showSettings && mainPresentationsEnabled && !sidebar) AppSettings(
                    model, wide = false, selectProvider, manageAccount = { accountProvider = it },
                    openDownloads = openSettingsDownloads, dismiss = closeSettings,
                )
            }
        }
    }
    accountProvider?.takeIf { mainPresentationsEnabled }?.let { account ->
        AccountDialog(model, account, openCollection = {
            showSettings = false
            openCollection(it)
        }, onSignOut = resetNavigation, onFilter = selectProvider, onSettings = {
            accountProvider = null
            openSettings()
        }) {
            accountProvider = null
            model.cancelAccountSignIn(account, adding = model.homeAccountState(account) == HomeAccountState.Expired)
        }
    }
}

@Composable
private fun RetainedPhoneTabs(
    selected: PhoneTab, modifier: Modifier, settings: (@Composable () -> Unit)?, slide: Boolean,
    content: @Composable (PhoneTab) -> Unit,
) {
    val measureGlass = LocalGlassMetricsVisible.current
    val visited = remember { mutableSetOf<PhoneTab>() }
    val tabs = remember(selected) { (visited + selected).toList() }
    SideEffect { visited.add(selected) }
    var incoming by remember { mutableStateOf(selected) }
    var outgoing by remember { mutableStateOf<PhoneTab?>(null) }
    var direction by remember { mutableIntStateOf(1) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(selected, slide, settings != null) {
        if (!slide || settings != null) {
            outgoing = null
            incoming = selected
            progress.snapTo(1f)
        } else if (incoming != selected) {
            progress.snapTo(0f)
            direction = if (selected.ordinal > incoming.ordinal) 1 else -1
            outgoing = incoming
            incoming = selected
            progress.animateTo(1f, tween(380, easing = CubicBezierEasing(.32f, .72f, 0f, 1f)))
            outgoing = null
        }
    }
    Layout(
        modifier = modifier.clipToBounds(),
        content = {
            tabs.forEach { tab ->
                key(tab) {
                    val visible = tab == selected && settings == null
                    CompositionLocalProvider(LocalPhoneTabVisible provides visible, LocalGlassMetricsVisible provides (visible && measureGlass)) {
                        Box(Modifier.fillMaxSize()) { content(tab) }
                    }
                }
            }
            if (settings != null) Box(Modifier.fillMaxSize()) { settings() }
        },
    ) { measurables, constraints ->
        val nextIndex = if (settings != null) tabs.size else tabs.indexOf(incoming)
        val next = measurables[nextIndex].measure(constraints)
        val old = outgoing?.takeIf { slide && settings == null }?.let { tab ->
            val position = tabs.indexOf(tab)
            if (position < 0 || position == nextIndex) null else measurables[position].measure(constraints)
        }
        layout(next.width, next.height) {
            if (old == null) next.placeRelative(0, 0)
            else {
                val distance = direction * next.width
                val fraction = progress.value
                old.placeRelative((-distance * fraction).toInt(), 0)
                next.placeRelative((distance * (1f - fraction)).toInt(), 0)
            }
        }
    }
}

@Composable
private fun AccountDialog(
    model: CodaModel, provider: MusicProvider, openCollection: (CatalogEntry) -> Unit,
    onSignOut: () -> Unit, onFilter: (MusicProvider?) -> Unit, onSettings: () -> Unit, dismiss: () -> Unit,
) {
    var switching by remember { mutableStateOf(false) }
    if (switching) {
        MusicAccountSwitcher(model, onFilter, onSettings) { switching = false }
        return
    }
    val profile = model.profileNickname(provider)
    if (profile == null || model.homeAccountState(provider) == HomeAccountState.Expired) {
        AccountSignInDialog(model, provider, dismiss = dismiss)
        return
    }
    val netease = provider == MusicProvider.Netease
    val external = model.providerAccounts[provider]
    val status = if (netease) model.accountStatus else external?.status
    val playlists = if (netease) model.cloudPlaylists else external?.playlists.orEmpty()
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        CreateCloudPlaylistDialog(model, provider) { creating = false }
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(profile) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                status?.let { Text(it) }
                TextButton(onClick = { switching = true }) { Text("切换账号和平台") }
                if (netease || provider == MusicProvider.QQ) {
                    model.cloudLibraryStatus?.let { Text(it) }
                    OutlinedButton(onClick = { creating = true }, enabled = !model.cloudLibraryUpdating) { Text("新建歌单") }
                }
                if (playlists.isNotEmpty()) {
                    Text("我的歌单", style = MaterialTheme.typography.titleMedium)
                    LazyColumn(Modifier.heightIn(max = 290.dp)) {
                        itemsIndexed(playlists, key = { _, entry -> entry.id }) { _, entry ->
                            Text(
                                entry.title,
                                Modifier.fillMaxWidth().clickable {
                                    dismiss()
                                    openCollection(entry)
                                }.padding(vertical = 10.dp),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (netease) model.refreshCloudPlaylists() else model.refreshProviderAccount(provider)
            }) { Text("刷新歌单") }
        },
        dismissButton = {
            TextButton(onClick = {
                if (netease) model.signOut() else model.signOutProvider(provider)
                onSignOut()
                dismiss()
            }) { Text("退出登录") }
        },
    )
}

@Composable
internal fun CreateCloudPlaylistDialog(model: CodaModel, provider: MusicProvider = model.pageProvider, dismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var isPrivate by rememberSaveable { mutableStateOf(false) }
    GlassPlaylistWindow("新建歌单", dismiss, actions = {
        CompatibleGlassSurface(interactive = true) {
            TextButton(onClick = { model.createCloudPlaylist(name, isPrivate, provider); dismiss() },
                enabled = name.isNotBlank() && !model.cloudLibraryUpdating) { Text("创建") }
        }
    }) {
        val fieldShape = ContinuousGlassShape(12.dp)
        CompatibleGlassSurface(shape = fieldShape, role = GlassRole.Search, interactive = true) {
            OutlinedTextField(name, { if (it.length <= if (provider == MusicProvider.QQ) 20 else 100) name = it },
                Modifier.fillMaxWidth(), label = { Text("歌单名称") }, singleLine = true, shape = fieldShape,
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = isPrivate, onCheckedChange = { isPrivate = it })
            Text("设为私密歌单")
        }
    }
}

@Composable
internal fun DownloadsScreen(model: CodaModel) {
    if (model.downloadTasks.isEmpty() && model.downloaded.isEmpty()) {
        CenterMessage { Text("暂无下载") }
        return
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
        if (model.downloadTasks.isNotEmpty()) {
            item { Text("下载任务", style = MaterialTheme.typography.titleMedium) }
            itemsIndexed(model.downloadTasks, key = { _, (track, _) -> "task:${track.id}" }) { _, (track, work) ->
                val failed = work.state == WorkInfo.State.FAILED
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(when (work.state) {
                            WorkInfo.State.RUNNING -> "下载中 ${work.progress.getInt("percent", 0)}%"
                            WorkInfo.State.FAILED -> work.outputData.getString("message") ?: "下载失败"
                            else -> "等待网络与下载排期"
                        }, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { if (failed) model.download(track) else model.cancelDownload(track) }) {
                        Text(if (failed) "重试" else "取消")
                    }
                }
            }
        }
        if (model.downloaded.isNotEmpty()) {
            item { Text("已下载", style = MaterialTheme.typography.titleMedium) }
            itemsIndexed(model.downloaded, key = { _, track -> track.id }) { index, track ->
                TrackRow(track, model, { model.play(model.downloaded, index) })
            }
        }
    }
}

@Composable
internal fun CenterMessage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally, content = content,
    )
}

@Composable
internal fun TrackRow(
    track: Track, model: CodaModel, play: () -> Unit, remove: (() -> Unit)? = null,
    removeLabel: String = "从本地列表移除", libraryStyle: Boolean = false, rank: ChartRank? = null,
    homeStyle: Boolean = false, searchVersions: List<Track>? = null, playbackIntent: PlaybackIntent = PlaybackIntent.Normal,
) {
    val selected = model.current?.id == track.id
    val trackProvider = track.libraryProvider
    val openQQSong = LocalOpenQQSong.current
    val tabVisible = LocalPhoneTabVisible.current
    var actions by remember(track.id) { mutableStateOf(false) }
    var choosePlaylist by remember(track.id) { mutableStateOf(false) }
    var creatingPlaylist by remember(track.id) { mutableStateOf(false) }
    var related by remember(track.id) { mutableStateOf(false) }
    var versionsOpen by remember(track.id) { mutableStateOf(false) }
    if (tabVisible && versionsOpen) {
        SearchVersionsDialog("歌曲版本", searchVersions.orEmpty(), { model.catalogSearch.versions(track) },
            { it.playbackProvider }, { version -> model.play(listOf(version), 0, intent = PlaybackIntent.Version) }) { versionsOpen = false }
    }
    if (tabVisible && related) SimilarSongsDialog(track, model) { related = false }
    if (tabVisible && choosePlaylist) {
        val available = trackProvider?.let(model::accountPlaylists).orEmpty().filter { it.owned && !it.likedList }
        var filter by rememberSaveable(track.id) { mutableStateOf("") }
        val results = remember(available, filter) { available.filter { it.title.contains(filter.trim(), ignoreCase = true) } }
        GlassPlaylistWindow("添加到歌单", dismiss = { choosePlaylist = false }) {
            val searchFocus = LocalFocusManager.current
            SearchField(filter, { filter = it }, "搜索歌单", { searchFocus.clearFocus() }, capsule = true, glass = true)
            if (trackProvider != null) CompatibleGlassSurface(shape = ContinuousGlassShape(10.dp), interactive = true) {
                TextButton(enabled = !model.cloudLibraryUpdating, onClick = { creatingPlaylist = true }) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新建歌单")
                }
            }
            if (results.isEmpty()) Text(if (available.isEmpty()) "暂无可编辑歌单" else "没有找到匹配的歌单")
            else LazyColumn(Modifier.heightIn(max = 290.dp)) {
                itemsIndexed(results, key = { _, item -> item.id }) { _, item ->
                    Text(item.title, Modifier.fillMaxWidth().clickable {
                        choosePlaylist = false
                        model.changeCloudPlaylist(item, track, add = true)
                    }.padding(vertical = 12.dp))
                }
            }
        }
        if (creatingPlaylist && trackProvider != null) {
            CreateCloudPlaylistDialog(model, trackProvider) { creatingPlaylist = false }
        }
    }
    val colors = MaterialTheme.colorScheme
    val rowStyle = if (homeStyle) {
        Modifier.combinedClickable(onClick = play, onLongClickLabel = "歌曲操作", onLongClick = { actions = true })
            .height(homeTrackHeight()).padding(horizontal = 12.dp)
    } else if (libraryStyle) {
        Modifier.combinedClickable(onClick = play, onLongClickLabel = "歌曲操作", onLongClick = { actions = true })
            .heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp)
    } else {
        Modifier.clip(RoundedCornerShape(14.dp)).background(if (selected) colors.surfaceVariant else Color.Transparent)
            .clickable(onClick = play).padding(vertical = 7.dp)
    }
    val menu: @Composable () -> Unit = {
        CodaMenu(actions, { actions = false }, "歌曲操作", anchorVisible = tabVisible, width = 256.dp) {
            val favorite = model.favorites.any { it.id == track.id }
            CodaMenuItem(if (favorite) "取消收藏" else "收藏歌曲",
                icon = if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder) {
                actions = false
                model.favorite(track)
            }
            CodaMenuItem("下一首播放", icon = PlayerIcons.Next) {
                actions = false
                model.playNext(track, playbackIntent)
            }
            CodaMenuItem("加入待播", icon = Icons.AutoMirrored.Filled.List) {
                actions = false
                model.append(track, playbackIntent)
            }
            if (searchVersions != null && track.playbackProvider != null) {
                CodaMenuItem("跨平台版本") { actions = false; versionsOpen = true }
            }
            if (trackProvider == MusicProvider.Netease) {
                CodaMenuItem("相似歌曲", icon = PlayerIcons.PlaylistAdd) { actions = false; related = true }
            } else if (trackProvider == MusicProvider.QQ) {
                CodaMenuItem("歌曲相关内容") { actions = false; openQQSong(track) }
            }
            if (trackProvider != null && model.profileNickname(trackProvider) != null) {
                CodaMenuDivider()
                val liked = model.cloudLikeStatus(track)
                CodaMenuItem(if (liked == true) "从喜欢的歌曲移除" else "加入喜欢的歌曲",
                    icon = if (liked == true) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    enabled = liked != null && !model.cloudLibraryUpdating) {
                    actions = false
                    model.toggleCloudLike(track)
                }
                CodaMenuItem("添加到歌单", icon = PlayerIcons.PlaylistAdd, enabled = !model.cloudLibraryUpdating) {
                    actions = false
                    choosePlaylist = true
                }
            }
            val downloadable = model.canDownload(track)
            if (downloadable || remove != null) CodaMenuDivider()
            if (downloadable) {
                val work = model.downloads[track.id]
                val downloaded = model.downloaded.any { it.id == track.id }
                val active = work?.state?.isFinished == false
                val label = when {
                    downloaded -> "删除下载"
                    active -> "取消下载（${work?.progress?.getInt("percent", 0) ?: 0}%）"
                    work?.state == WorkInfo.State.FAILED -> "重试下载"
                    else -> "下载到本地（无线网络）"
                }
                val failure = if (work?.state == WorkInfo.State.FAILED && !downloaded) {
                    work.outputData.getString("message") ?: "下载失败"
                } else null
                CodaMenuItem(label, icon = if (downloaded) Icons.Default.Delete else PlayerIcons.Downloads,
                    destructive = downloaded, subtitle = failure) {
                    actions = false
                    when {
                        downloaded -> model.removeDownload(track)
                        active -> model.cancelDownload(track)
                        else -> model.download(track)
                    }
                }
            }
            if (remove != null) CodaMenuItem(removeLabel, icon = Icons.Default.Close, destructive = true) {
                actions = false
                remove()
            }
        }
    }
    Row(Modifier.fillMaxWidth().then(rowStyle), verticalAlignment = Alignment.CenterVertically) {
        if (rank != null && !homeStyle) TrackChartRank(rank)
        val artworkSize = if (homeStyle) homeTrackArtworkSize() else if (libraryStyle) 48.dp else 44.dp
        Artwork(track, Modifier.size(artworkSize), pixels = 128, continuous = homeStyle)
        SongText(track, Modifier.weight(1f).padding(start = 12.dp), libraryStyle, selected, homeStyle)
        if (homeStyle) {
            Box(Modifier.padding(start = 12.dp).width(if (rank == null) 36.dp else HomeChartRankWidth),
                contentAlignment = Alignment.Center) {
                when {
                    selected -> PlayingIndicator(model.playing, Modifier)
                    rank != null -> TrackChartRank(rank, homeStyle = true)
                    track.duration > 0 -> Text(timeText(track.duration), fontSize = 13.sp, lineHeight = 17.sp,
                        color = colors.onSurfaceVariant.copy(alpha = .74f), maxLines = 1,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                }
            }
        } else if (libraryStyle && selected) PlayingIndicator(model.playing, Modifier.padding(start = 8.dp))
        else if (track.duration > 0) Text(timeText(track.duration), fontSize = if (libraryStyle) 13.sp else 12.sp,
            color = colors.onSurfaceVariant.copy(alpha = if (libraryStyle) .74f else 1f), modifier = Modifier.padding(start = 8.dp))
        if (libraryStyle) menu() else Box {
            IconButton(onClick = { actions = true }, modifier = Modifier.size(36.dp)) {
                Icon(PlayerIcons.More, "歌曲操作", Modifier.size(20.dp))
            }
            menu()
        }
    }
}

@Composable
internal fun SongText(
    track: Track, modifier: Modifier = Modifier, libraryStyle: Boolean = false, selected: Boolean = false,
    homeStyle: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (libraryStyle) 4.dp else 3.dp)) {
        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (homeStyle) LocalTextStyle.current.copy(fontSize = 17.sp, lineHeight = 22.sp, letterSpacing = 0.sp)
                else LocalTextStyle.current,
            fontWeight = if (libraryStyle) FontWeight.Medium else FontWeight.SemiBold,
            color = if (libraryStyle && selected) colors.primary else LocalContentColor.current)
        val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(if (libraryStyle) " - " else " · ")
        if (subtitle.isNotEmpty()) Text(
            subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = when {
                homeStyle -> MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp)
                libraryStyle -> MaterialTheme.typography.bodyMedium
                else -> MaterialTheme.typography.bodySmall
            },
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Artwork(
    track: Track, modifier: Modifier = Modifier, radius: androidx.compose.ui.unit.Dp = 6.dp, pixels: Int = 384,
    circular: Boolean = false,
    continuous: Boolean = false,
    imageRequest: ImageRequest? = null,
    placeholder: @Composable () -> Unit = {
        Icon(if (circular) Icons.Default.Person else PlayerIcons.Note, null, Modifier.fillMaxSize(.38f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .38f))
    },
) {
    Box(
        modifier.drawWithCache {
            // Clip the pixels when recording the backdrop too. Android 9 can lose layer outlines on replay.
            val corner = if (circular) size.minDimension / 2 else radius.toPx()
            val corners = if (continuous && !circular) {
                ContinuousArtworkShape(radius).createOutline(size, layoutDirection, this).path
            } else Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(corner))) }
            onDrawWithContent { clipPath(corners) { this@onDrawWithContent.drawContent() } }
        }.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        placeholder()
        if (track.artwork != null) AsyncImage(
            model = imageRequest ?: remember(track.artwork, pixels) { coverUrl(track.artwork, pixels) }, contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
        )
    }
}

internal fun coverUrl(url: String, pixels: Int): String {
    val parsed = url.toHttpUrlOrNull() ?: return url
    if (!parsed.host.endsWith(".music.126.net")) return url
    return parsed.newBuilder().scheme("https").setQueryParameter("param", "${pixels}y${pixels}").build().toString()
}

internal fun timeText(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
