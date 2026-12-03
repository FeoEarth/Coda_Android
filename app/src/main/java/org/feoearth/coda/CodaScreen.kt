package org.feoearth.coda

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.work.WorkInfo
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

internal val LocalPhoneTabVisible = compositionLocalOf { true }

@Composable
fun CodaScreen(model: CodaModel, pendingSearch: String?, consumeSearch: () -> Unit) {
    var navigation by rememberSaveable { mutableStateOf(PhoneNavigation()) }
    val route = navigation.current
    val tab = route.tab
    val page = route.page
    var query by rememberSaveable { mutableStateOf("") }
    var searchTab by rememberSaveable { mutableStateOf(SearchTab.All) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var accountProvider by rememberSaveable { mutableStateOf<MusicProvider?>(null) }
    val provider = model.selectedProvider
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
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
    var playerSource by remember { mutableStateOf<Rect?>(null) }
    val mainPresentationsEnabled = model.onboarding.nextStep == null
    // Haze uses platform RenderEffect on API 31+. Its older blur waits on the first draw.
    val dockHaze = rememberHazeState()
    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val displayedDark = route.collectionStateKey?.let(detailSchemes::get) ?: dark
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
            navigation = navigation.replace(PhoneDestination(PhoneTab.Explore)).copy(tab = PhoneTab.Explore)
            model.selectProvider(MusicProvider.Netease)
            searchTab = SearchTab.All
            query = pendingSearch
            consumeSearch()
        }
    }
    LaunchedEffect(tab, page, route.exploreCategory, provider, model.account?.id, model.subscriptionSessionVersion) {
        if (tab == PhoneTab.Home || model.account == null || provider != MusicProvider.Netease) model.loadPersonalHome()
        if (tab == PhoneTab.Home || page == PhonePage.Charts || (tab == PhoneTab.Explore && provider != MusicProvider.Netease)) {
            model.loadCharts(provider)
        }
        if (provider == MusicProvider.Netease) {
            val feed = when {
                page == PhonePage.Daily -> DiscoveryFeed.Daily
                page == PhonePage.Radio -> DiscoveryFeed.Radio
                page == PhonePage.Playlists || route.exploreCategory == "推荐歌单" ||
                    (page == null && tab != PhoneTab.Library) -> DiscoveryFeed.Playlists
                else -> null
            }
            if (feed != null) model.loadDiscovery(feed)
        }
    }
    val exploreRoot = tab == PhoneTab.Explore && route.page == null && route.collection == null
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
    LaunchedEffect(exploreRoot, query, searchTab, provider) {
        if (exploreRoot) {
            if (query.isBlank() || provider == MusicProvider.Qishui) model.clearSearch() else {
                delay(400)
                model.search(query, searchTab, provider)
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

    val back = {
        when {
            expanded -> expanded = false
            route.depth > 0 -> {
                focus.clearFocus()
                navigation = navigation.replace(route.parent())
            }
            tab == PhoneTab.Explore && query.isNotEmpty() -> { query = ""; focus.clearFocus() }
            else -> navigation = navigation.select(PhoneTab.Home)
        }
    }
    BackHandler(immersive || page != null || tab != PhoneTab.Home, onBack = back)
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
        navigation = navigation.select(it)
    }
    val dragToTab: (PhoneTab) -> Unit = {
        val next = navigation.select(it, popToRootOnReselect = false)
        if (navigation != next) {
            focus.clearFocus()
            navigation = next
        }
    }
    val selectProvider: (MusicProvider) -> Unit = {
        if (provider != it) navigation = navigation.copy(destinations = emptyMap())
        if (provider != it) searchTab = SearchTab.All
        model.selectProvider(it)
    }
    CodaMenuHost(Modifier.fillMaxSize()) {
        val sidebar = maxWidth >= 720.dp && maxHeight >= 480.dp
        Scaffold(
            modifier = if (expanded) Modifier.clearAndSetSemantics {} else Modifier,
            containerColor = dockColors.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!keyboardVisible) MaterialTheme(colorScheme = dockColors) {
                    PhoneDock(model, dockHaze, dockInsets, tab, onTab = selectTab, onDragTab = dragToTab,
                        openPlayer = { if (model.current != null) expanded = true }, onPlayerBounds = { playerSource = it },
                        showTabs = !sidebar)
                }
            },
        ) { padding ->
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
            val dockBackdrop = if (!keyboardVisible && dockHaze.blurEnabled) Modifier.hazeSource(dockHaze) else Modifier
            // The dock's measured height includes the system inset. Reserve it once in the content area.
            val bottom = (padding.calculateBottomPadding() - dockInsets.asPaddingValues().calculateBottomPadding())
                .coerceAtLeast(0.dp)
            Row(Modifier.fillMaxSize().windowInsetsPadding(dockInsets).then(dockBackdrop)) {
                if (sidebar) {
                    TabletNavigation(tab, provider, selectTab, selectProvider,
                        onAccount = openAccount, onSettings = { showSettings = true },
                        bottom = bottom)
                    VerticalDivider()
                }
                RetainedPhoneTabs(tab, Modifier.weight(1f).fillMaxHeight()) { mountedTab ->
                    val destination = navigation.destination(mountedTab)
                    val selected = mountedTab == tab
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
                                    })
                            }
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
                                    if (keyword.isNotBlank() && provider != MusicProvider.Qishui) {
                                        model.search(keyword, searchTab, provider)
                                    }
                                }, onProvider = selectProvider, onAccount = openAccount, onSettings = { showSettings = true },
                                onSignOut = resetNavigation)
                        }
                    }
                }
            }
        }
        PlayerPresentation(model, expanded && mainPresentationsEnabled, if (keyboardVisible) null else playerSource,
            onNeteaseLogin = { accountProvider = MusicProvider.Netease }) { expanded = false }
        if (showSettings && mainPresentationsEnabled) AppSettings(
            model, sidebar, selectProvider, manageAccount = { accountProvider = it },
            openDownloads = {
                showSettings = false
                focus.clearFocus()
                val downloads = PhoneDestination(PhoneTab.Library, PhonePage.Downloads)
                navigation = navigation.replace(downloads).copy(tab = downloads.tab)
            },
            dismiss = { showSettings = false },
        )
    }
    accountProvider?.takeIf { mainPresentationsEnabled }?.let { account ->
        AccountDialog(model, account, openCollection = {
            showSettings = false
            openCollection(it)
        }, onSignOut = resetNavigation) {
            accountProvider = null
            if (account == MusicProvider.Netease) model.cancelLogin() else model.cancelProviderLogin(account)
        }
    }
}

@Composable
private fun RetainedPhoneTabs(selected: PhoneTab, modifier: Modifier, content: @Composable (PhoneTab) -> Unit) {
    val visited = remember { mutableSetOf<PhoneTab>() }
    val tabs = remember(selected) { (visited + selected).toList() }
    SideEffect { visited.add(selected) }
    val selectedIndex = tabs.indexOf(selected)
    Layout(
        modifier = modifier,
        content = {
            tabs.forEach { tab ->
                key(tab) {
                    CompositionLocalProvider(LocalPhoneTabVisible provides (tab == selected)) {
                        Box(Modifier.fillMaxSize()) { content(tab) }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        // Keep scroll state and loaded artwork alive without laying out the hidden tabs.
        val page = measurables[selectedIndex].measure(constraints)
        layout(page.width, page.height) { page.placeRelative(0, 0) }
    }
}

@Composable
internal fun HandoffSettings(model: CodaModel, dismiss: () -> Unit) {
    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::connectHandoff)
    LaunchedEffect(model.handoffConnected, model.account?.id) { model.refreshHandoff() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("跨设备接续") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("选择其他设备也能访问的 Coda 同步文件夹，使用同一网易云账号接续播放。")
                if (!model.handoffConnected) {
                    OutlinedButton(onClick = { select.launch(null) }, enabled = !model.handoffWorking) { Text("选择同步文件夹") }
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = model::publishHandoff,
                            enabled = !model.handoffWorking && model.account != null && model.current != null && !model.playingPreview) {
                            Text("共享进度")
                        }
                        TextButton(onClick = model::refreshHandoff,
                            enabled = !model.handoffWorking && model.account != null) { Text("刷新") }
                        TextButton(onClick = model::disconnectHandoff, enabled = !model.handoffWorking) { Text("断开") }
                    }
                    OutlinedButton(onClick = model::syncHandoffSettings, enabled = !model.handoffWorking) {
                        Text("同步播放和歌词设置")
                    }
                    if (model.account == null) Text("播放接续需要先登录网易云音乐")
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        itemsIndexed(model.handoffOffers, key = { _, offer -> offer.deviceID }) { _, offer ->
                            Column(Modifier.fillMaxWidth().clickable(enabled = !model.handoffWorking) {
                                model.continueHandoff(offer)
                            }.padding(vertical = 8.dp)) {
                                Text(offer.track.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text("${offer.device} · ${timeText(offer.position)}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (model.handoffWorking) CircularProgressIndicator(Modifier.size(26.dp))
                model.handoffStatus?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("完成") } },
    )
}

@Composable
internal fun AccountDialog(
    model: CodaModel, provider: MusicProvider, openCollection: (CatalogEntry) -> Unit = {},
    onSignOut: () -> Unit = {}, onSignedIn: (() -> Unit)? = null, dismiss: () -> Unit,
) {
    val netease = provider == MusicProvider.Netease
    val qishui = provider == MusicProvider.Qishui
    val context = LocalContext.current
    val external = model.providerAccounts[provider] ?: ProviderAccountState()
    val profile = if (netease) model.account?.nickname else external.nickname
    if (profile != null && onSignedIn != null) {
        LaunchedEffect(provider, profile) { onSignedIn() }
        return
    }
    val qr = if (netease) model.loginUrl else external.qr
    val status = if (netease) model.accountStatus else external.status
    val working = if (netease) model.loginWorking else external.working
    val playlists = if (netease) model.cloudPlaylists else external.playlists
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        CreateCloudPlaylistDialog(model) { creating = false }
        return
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(profile ?: "登录${provider.label}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                status?.let { Text(it) }
                if (qishui && profile == null && !working) {
                    Text("可从已有 Coda 设备导出的登录数据导入汽水账号。")
                }
                val imageBytes = external.qrImage
                if (imageBytes != null) {
                    val original = remember(imageBytes) {
                        android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)?.asImageBitmap()
                    }
                    if (original != null) Image(original, contentDescription = "QQ 登录二维码", modifier = Modifier.size(210.dp))
                } else if (qr != null) {
                    val image = remember(qr) {
                        val side = 256
                        val matrix = QRCodeWriter().encode(qr, BarcodeFormat.QR_CODE, side, side)
                        val pixels = IntArray(side * side) { index ->
                            if (matrix.get(index % side, index / side)) android.graphics.Color.BLACK
                            else android.graphics.Color.WHITE
                        }
                        android.graphics.Bitmap.createBitmap(pixels, side, side, android.graphics.Bitmap.Config.ARGB_8888)
                            .asImageBitmap()
                    }
                    Image(image, contentDescription = "${provider.label}登录二维码", modifier = Modifier.size(210.dp))
                }
                if (netease && profile != null) {
                    model.cloudLibraryStatus?.let { Text(it) }
                    OutlinedButton(onClick = { creating = true }, enabled = !model.cloudLibraryUpdating) { Text("新建歌单") }
                }
                if (profile != null && playlists.isNotEmpty()) {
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
            if (profile == null && qishui) {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    val data = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                    model.importQishuiTransfer(data)
                }, enabled = !working) { Text("从剪贴板导入") }
            } else if (profile == null) TextButton(
                onClick = { if (netease) model.startLogin() else model.startProviderLogin(provider) }, enabled = !working,
            ) {
                Text(if (qr == null && external.qrImage == null) "获取二维码" else "等待扫码")
            } else TextButton(onClick = {
                if (netease) model.refreshCloudPlaylists() else model.refreshProviderAccount(provider)
            }) { Text("刷新歌单") }
        },
        dismissButton = {
            if (profile == null) TextButton(onClick = dismiss) { Text("关闭") }
            else TextButton(onClick = {
                if (netease) model.signOut() else model.signOutProvider(provider)
                onSignOut()
                dismiss()
            }) { Text("退出登录") }
        },
    )
}

@Composable
internal fun CreateCloudPlaylistDialog(model: CodaModel, dismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var isPrivate by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("新建歌单") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { if (it.length <= 100) name = it },
                    label = { Text("歌单名称") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isPrivate, onCheckedChange = { isPrivate = it })
                    Text("设为私密歌单")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { model.createCloudPlaylist(name, isPrivate); dismiss() },
                enabled = name.isNotBlank() && !model.cloudLibraryUpdating) { Text("创建") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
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
private fun CenterMessage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally, content = content,
    )
}

@Composable
internal fun TrackRow(
    track: Track, model: CodaModel, play: () -> Unit, remove: (() -> Unit)? = null,
    removeLabel: String = "从本地列表移除", libraryStyle: Boolean = false,
) {
    val selected = model.current?.id == track.id
    val tabVisible = LocalPhoneTabVisible.current
    var actions by remember(track.id) { mutableStateOf(false) }
    var choosePlaylist by remember(track.id) { mutableStateOf(false) }
    if (tabVisible && choosePlaylist) {
        val available = model.cloudPlaylists.filter { it.owned && !it.likedList }
        AlertDialog(
            onDismissRequest = { choosePlaylist = false },
            title = { Text("加入网易云歌单") },
            text = {
                if (available.isEmpty()) Text("暂无可编辑歌单")
                else LazyColumn(Modifier.heightIn(max = 290.dp)) {
                    itemsIndexed(available, key = { _, item -> item.id }) { _, item ->
                        Text(item.title, Modifier.fillMaxWidth().clickable {
                            choosePlaylist = false
                            model.changeCloudPlaylist(item, track, add = true)
                        }.padding(vertical = 12.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosePlaylist = false }) { Text("关闭") } },
        )
    }
    val colors = MaterialTheme.colorScheme
    val rowStyle = if (libraryStyle) {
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
                model.playNext(track)
            }
            CodaMenuItem("加入待播", icon = Icons.AutoMirrored.Filled.List) {
                actions = false
                model.append(track)
            }
            val neteaseID = track.id.toLongOrNull()
            if (neteaseID != null && model.account != null) {
                CodaMenuDivider()
                val liked = neteaseID in model.cloudLikedIDs
                CodaMenuItem(if (liked) "取消网易云喜欢" else "加入网易云喜欢",
                    icon = if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    enabled = !model.cloudLibraryUpdating) {
                    actions = false
                    model.toggleCloudLike(track)
                }
                CodaMenuItem("加入网易云歌单", icon = PlayerIcons.PlaylistAdd, enabled = !model.cloudLibraryUpdating) {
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
        Artwork(track, Modifier.size(if (libraryStyle) 48.dp else 44.dp), pixels = 128)
        SongText(track, Modifier.weight(1f).padding(start = 12.dp), libraryStyle, selected)
        if (libraryStyle && selected) PlayingIndicator(model.playing, Modifier.padding(start = 8.dp))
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
internal fun SongText(track: Track, modifier: Modifier = Modifier, libraryStyle: Boolean = false, selected: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (libraryStyle) 4.dp else 3.dp)) {
        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (libraryStyle) FontWeight.Medium else FontWeight.SemiBold,
            color = if (libraryStyle && selected) colors.primary else LocalContentColor.current)
        val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(if (libraryStyle) " - " else " · ")
        if (subtitle.isNotEmpty()) Text(
            subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (libraryStyle) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Artwork(
    track: Track, modifier: Modifier = Modifier, radius: androidx.compose.ui.unit.Dp = 6.dp, pixels: Int = 384,
    circular: Boolean = false,
    placeholder: @Composable () -> Unit = {
        Icon(if (circular) Icons.Default.Person else PlayerIcons.Note, null, Modifier.fillMaxSize(.38f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .38f))
    },
) {
    Box(
        modifier.drawWithCache {
            // Clip the pixels when recording the backdrop too. Android 9 can lose layer outlines on replay.
            val corner = if (circular) size.minDimension / 2 else radius.toPx()
            val corners = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(corner))) }
            onDrawWithContent { clipPath(corners) { this@onDrawWithContent.drawContent() } }
        }.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        placeholder()
        if (track.artwork != null) AsyncImage(
            model = remember(track.artwork, pixels) { coverUrl(track.artwork, pixels) }, contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
        )
    }
}

internal fun coverUrl(url: String, pixels: Int): String {
    val parsed = url.toHttpUrlOrNull() ?: return url
    if (!parsed.host.endsWith(".music.126.net")) return url
    return parsed.newBuilder().scheme("https").setQueryParameter("param", "${pixels}y${pixels}").build().toString()
}

@Composable
internal fun LyricsPanel(model: CodaModel, track: Track?, state: LazyListState) {
    val lines = model.lyrics
    when {
        model.loadingLyrics && lines.isEmpty() -> CenterMessage { CircularProgressIndicator(Modifier.size(28.dp)) }
        model.lyricsError != null && lines.isEmpty() -> CenterMessage {
            Text(model.lyricsError.orEmpty())
            TextButton(onClick = { model.loadLyrics(track, retry = true) }) { Text("重试") }
        }
        lines.isEmpty() -> CenterMessage { Text("暂无同步歌词", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else -> Column(Modifier.fillMaxSize()) {
            model.lyricsError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            val active by remember(model) { derivedStateOf { Lyrics.activeIndex(model.lyrics, model.position + model.lyricOffset) } }
            val dragging by state.interactionSource.collectIsDraggedAsState()
            var following by remember(track?.id) { mutableStateOf(true) }
            var positioned by remember(track?.id, lines) { mutableStateOf(false) }
            LaunchedEffect(dragging) {
                if (dragging) {
                    following = false
                } else if (!following) {
                    snapshotFlow { state.isScrollInProgress }.first { !it }
                    delay(3_000)
                    following = true
                }
            }
            LaunchedEffect(active, lines, following) {
                if (!following) return@LaunchedEffect
                val target = active.coerceIn(lines.indices)
                if (!positioned || !ValueAnimator.areAnimatorsEnabled()) {
                    state.scrollToItem(target)
                    positioned = true
                } else if (state.firstVisibleItemIndex != target || state.firstVisibleItemScrollOffset != 0) {
                    state.animateScrollToItem(target)
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                LazyColumn(state = state, contentPadding = PaddingValues(top = maxHeight * .36f, bottom = maxHeight * .64f)) {
                    itemsIndexed(lines, key = { index, line -> "$index/${line.time}" }) { index, line ->
                        val current = index == active
                        val muted = Color.White.copy(alpha = .38f)
                        Column(Modifier.fillMaxWidth().clickable {
                            following = true
                            model.seek((line.time - model.lyricOffset).coerceAtLeast(0L))
                        }.padding(vertical = 9.dp)) {
                            if (current && line.syllables.isNotEmpty()) {
                                val timing = model.position + model.lyricOffset
                                val annotated = buildAnnotatedString {
                                    line.syllables.forEach { unit ->
                                        withStyle(SpanStyle(color = if (unit.time <= timing) Color.White else muted)) {
                                            append(unit.text)
                                        }
                                    }
                                }
                                Text(annotated, fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold)
                            } else {
                                Text(line.text, fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold,
                                    color = if (current) Color.White else muted)
                            }
                            if (model.showRomanization) line.romanization?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = if (current) Color.White else muted)
                            }
                            if (model.showTranslation) line.translation?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = if (current) Color.White else muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CommentsPanel(model: CodaModel, track: Track?, onNeteaseLogin: () -> Unit) {
    if (track == null || track.localUri != null) {
        CenterMessage { Text("本地歌曲没有平台评论") }
        return
    }
    var hot by rememberSaveable { mutableStateOf(true) }
    var editor by rememberSaveable(track.id) { mutableStateOf("") }
    var replying by remember(track.id) { mutableStateOf<SongComment?>(null) }
    var deleting by remember(track.id) { mutableStateOf<SongComment?>(null) }
    val netease = track.id.toLongOrNull() != null
    val editable = netease && model.account != null
    LaunchedEffect(track.id, hot) { model.loadComments(track, hot) }
    val saved = model.commentSaved
    var observed by remember { mutableIntStateOf(saved) }
    LaunchedEffect(saved) {
        if (saved != observed) {
            observed = saved
            editor = ""
            replying = null
        }
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除这条评论？") },
            text = { Text(item.content) },
            confirmButton = { TextButton(onClick = {
                deleting = null
                model.removeComment(track, item)
            }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("歌曲评论", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!track.id.startsWith("kugou:")) CommentSort(hot, !model.commentPosting) { hot = it }
        }
        model.commentsError?.let { error ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { model.loadComments(track, hot) }) { Text("重试") }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 8.dp)) {
            itemsIndexed(model.comments, key = { _, comment -> comment.id }) { _, item ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text(item.author, style = MaterialTheme.typography.titleSmall)
                    Text(item.content, Modifier.padding(top = 4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (editable) {
                            TextButton(onClick = { model.toggleCommentLike(track, item) }, enabled = !model.commentPosting) {
                                Text(if (item.liked) "已赞 ${item.likes}" else "点赞 ${item.likes}")
                            }
                            TextButton(onClick = { replying = item }, enabled = !model.commentPosting) { Text("回复") }
                            if (item.owner == model.account?.id) {
                                TextButton(onClick = { deleting = item }, enabled = !model.commentPosting) { Text("删除") }
                            }
                        } else if (item.likes > 0) {
                            Text("${item.likes} 赞", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 5.dp))
                        }
                    }
                }
                HorizontalDivider()
            }
            item {
                when {
                    model.commentsLoading -> CircularProgressIndicator(Modifier.size(23.dp).padding(top = 4.dp))
                    model.moreComments -> TextButton(onClick = { model.loadComments(track, hot, next = true) }) { Text("加载更多") }
                    model.comments.isEmpty() && model.commentsError == null -> Text("暂无评论", Modifier.padding(top = 9.dp))
                }
            }
        }
        if (editable) {
            replying?.let { comment ->
                TextButton(onClick = { replying = null }) { Text("回复 ${comment.author} · 取消") }
            }
            Row(
                Modifier.fillMaxWidth().imePadding(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(editor, { if (it.length <= 500) editor = it }, Modifier.weight(1f),
                    label = { Text("写评论") }, maxLines = 3, enabled = !model.commentPosting)
                Button(onClick = { model.sendComment(track, hot, editor, replying) },
                    enabled = editor.isNotBlank() && !model.commentPosting) { Text("发送") }
            }
        } else if (netease) TextButton(onClick = onNeteaseLogin) { Text("登录网易云音乐后发表评论") }
    }
}

@Composable
private fun CommentSort(hot: Boolean, enabled: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.width(156.dp).height(44.dp).padding(vertical = 5.dp)
        .background(Color.Black.copy(alpha = .14f), RoundedCornerShape(8.dp)).padding(3.dp)
        .selectableGroup()) {
        listOf(true, false).forEach { option ->
            val selected = hot == option
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                .background(if (selected) Color.White.copy(alpha = .18f) else Color.Transparent)
                .selectable(selected, enabled = enabled, role = Role.Tab) { select(option) },
                contentAlignment = Alignment.Center) {
                Text(if (option) "热门" else "最新", fontSize = 12.sp,
                    color = Color.White.copy(alpha = if (selected) 1f else .7f))
            }
        }
    }
}

internal fun timeText(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
