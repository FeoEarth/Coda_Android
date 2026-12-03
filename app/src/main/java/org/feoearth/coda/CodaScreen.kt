package org.feoearth.coda

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

@Composable
fun CodaScreen(model: CodaModel, pendingSearch: String?, consumeSearch: () -> Unit) {
    var navigation by rememberSaveable { mutableStateOf(PhoneNavigation()) }
    val route = navigation.current
    val tab = route.tab
    val page = route.page
    val routeTransition = updateTransition(route, label = "Phone navigation")
    val keepCollections = navigation.destinations.values.flatMap { it.collections }.toSet() +
        routeTransition.currentState.collections
    LaunchedEffect(keepCollections) { model.retainCollections(keepCollections) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchTab by rememberSaveable { mutableStateOf(SearchTab.All) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var accountProvider by rememberSaveable { mutableStateOf<MusicProvider?>(null) }
    val provider = model.selectedProvider
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    val pageStates = rememberSaveableStateHolder()
    var savedCollectionKeys by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val collectionKeys = navigation.destinations.values.flatMap { it.collectionStateKeys }
    LaunchedEffect(collectionKeys) {
        (savedCollectionKeys - collectionKeys.toSet()).forEach(pageStates::removeState)
        savedCollectionKeys = ArrayList(collectionKeys)
    }
    var playerSource by remember { mutableStateOf<Rect?>(null) }
    // Haze uses platform RenderEffect on API 31+. Its older blur waits on the first draw.
    val dockHaze = rememberHazeState()
    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    var detailScheme by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val displayedDark = detailScheme?.takeIf { it.first == route.collectionStateKey }?.second ?: dark
    val immersive = expanded || route.collection != null
    SideEffect {
        activity?.window?.let { window ->
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = !displayedDark && !expanded
            bars.isAppearanceLightNavigationBars = !displayedDark && !expanded
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = !immersive
            } else {
                window.navigationBarColor = when {
                    immersive -> android.graphics.Color.TRANSPARENT
                    dark -> 0xB31B1B1B.toInt()
                    else -> 0xE6FFFFFF.toInt()
                }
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
    LaunchedEffect(tab, page, provider, model.account?.id) {
        if (tab == PhoneTab.Home || model.account == null || provider != MusicProvider.Netease) model.loadPersonalHome()
        if (tab == PhoneTab.Home || tab == PhoneTab.Explore || page == PhonePage.Charts) model.loadCharts(provider)
        if (provider == MusicProvider.Netease && tab != PhoneTab.Library) {
            model.loadDiscovery(when (page) {
                PhonePage.Daily -> "每日推荐"
                PhonePage.Radio -> "私人 FM"
                else -> "歌单推荐"
            })
        }
    }
    val exploreRoot = tab == PhoneTab.Explore && route.page == null && route.collection == null
    val keywordQuery = query.trim()
    var searchKeywords by remember(exploreRoot, keywordQuery, provider) {
        mutableStateOf<Result<List<SearchKeyword>>?>(null)
    }
    LaunchedEffect(exploreRoot, keywordQuery, provider) {
        if (!exploreRoot) return@LaunchedEffect
        if (keywordQuery.isNotBlank()) delay(240)
        searchKeywords = try {
            Result.success(withContext(Dispatchers.IO) { SearchKeywords.load(provider, keywordQuery) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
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
    accountProvider?.let { account ->
        AccountDialog(model, account, openCollection, onSignOut = resetNavigation) {
            accountProvider = null
            if (account == MusicProvider.Netease) model.cancelLogin() else model.cancelProviderLogin(account)
        }
    }
    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val selectTab: (PhoneTab) -> Unit = {
        focus.clearFocus()
        navigation = navigation.select(it)
    }
    val selectProvider: (MusicProvider) -> Unit = {
        if (provider != it) navigation = navigation.copy(destinations = emptyMap())
        if (provider != it) searchTab = SearchTab.All
        model.selectProvider(it)
    }
    if (showSettings) PlaybackSettings(model, selectProvider, manageAccount = {
        showSettings = false
        accountProvider = it
    }) { showSettings = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidebar = maxWidth >= 720.dp && maxHeight >= 480.dp
        Scaffold(
            modifier = if (expanded) Modifier.clearAndSetSemantics {} else Modifier,
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!keyboardVisible) MaterialTheme(colorScheme = if (displayedDark) CodaNight else CodaDay) {
                    PhoneDock(model, dockHaze, tab, onTab = selectTab,
                        openPlayer = { if (model.current != null) expanded = true }, onPlayerBounds = { playerSource = it },
                        showTabs = !sidebar)
                }
            },
        ) { padding ->
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
            val dockBackdrop = if (dockHaze.blurEnabled) Modifier.hazeSource(dockHaze) else Modifier
            Row(Modifier.fillMaxSize().then(dockBackdrop)) {
                if (sidebar) {
                    TabletNavigation(tab, provider, selectTab, selectProvider,
                        onAccount = openAccount, onSettings = { showSettings = true },
                        bottom = padding.calculateBottomPadding())
                    VerticalDivider()
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    routeTransition.AnimatedContent(Modifier.fillMaxSize(), transitionSpec = {
                        if (initialState.tab != targetState.tab) {
                            fadeIn(snap()) togetherWith fadeOut(snap())
                        } else if (targetState.depth > initialState.depth) {
                            slideInHorizontally(tween(285)) { it * direction } togetherWith
                                slideOutHorizontally(tween(285)) { -it * direction / 4 }
                        } else {
                            (slideInHorizontally(tween(265)) { -it * direction / 4 } togetherWith
                                slideOutHorizontally(tween(265)) { it * direction }).apply { targetContentZIndex = -1f }
                        }
                    }, contentKey = { it.collectionStateKey ?: it.pageStateKey }) { destination ->
                        val bottom = padding.calculateBottomPadding()
                        val entry = destination.collection
                        val semanticVisibility = if (destination != route) Modifier.clearAndSetSemantics {} else Modifier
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
                                    onColorScheme = { detailScheme = stateKey to it }, current = destination == route,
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
        PlayerPresentation(model, expanded, if (keyboardVisible) null else playerSource) { expanded = false }
    }
}

@Composable
private fun PlaybackSettings(
    model: CodaModel, selectProvider: (MusicProvider) -> Unit, manageAccount: (MusicProvider) -> Unit, dismiss: () -> Unit,
) {
    var sources by remember { mutableStateOf(false) }
    var sync by remember { mutableStateOf(false) }
    var storage by remember { mutableStateOf(false) }
    if (storage) {
        StorageSettings { storage = false }
        return
    }
    if (sync) {
        HandoffSettings(model) { sync = false }
        return
    }
    if (sources) {
        SourceSettings(model) { sources = false }
        return
    }
    var remaining by remember { mutableLongStateOf(0L) }
    LaunchedEffect(model.sleepDeadline) {
        while (true) {
            remaining = (model.sleepDeadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
            if (remaining == 0L) break
            delay(1_000)
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MusicAccountCards(model, selectProvider, manageAccount)
                HorizontalDivider()
                var qualityMenu by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("播放音质偏好", Modifier.weight(1f))
                    Box {
                        TextButton(onClick = { qualityMenu = true }) { Text(model.audioQuality.label) }
                        DropdownMenu(expanded = qualityMenu, onDismissRequest = { qualityMenu = false }) {
                            AudioQuality.entries.forEach { quality ->
                                DropdownMenuItem(text = { Text(quality.label) }, onClick = {
                                    qualityMenu = false
                                    model.changeAudioQuality(quality)
                                })
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("播放页常亮", Modifier.weight(1f))
                    Switch(checked = model.stayAwake, onCheckedChange = model::changeStayAwake)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("允许与其他应用同时播放", Modifier.weight(1f))
                    Switch(checked = model.mixAudio, onCheckedChange = model::changeMixAudio)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("官方音源失败时尝试其他平台", Modifier.weight(1f))
                    Switch(model.alternateStreams, onCheckedChange = model::changeAlternateStreams)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { sources = true }) { Text("自定义音源") }
                    TextButton(onClick = { sync = true }) { Text("跨设备接续") }
                }
                TextButton(onClick = { storage = true }) { Text("存储空间") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("显示歌词翻译", Modifier.weight(1f))
                    Switch(model.showTranslation, onCheckedChange = model::changeLyricTranslation)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("显示罗马音", Modifier.weight(1f))
                    Switch(model.showRomanization, onCheckedChange = model::changeLyricRomanization)
                }
                HorizontalDivider()
                Text(if (remaining > 0L) "定时停止 · ${timeText(remaining)}" else "定时停止",
                    style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (minutes in listOf(15, 30, 60)) {
                        OutlinedButton(onClick = { model.setSleepTimer(minutes) }) { Text("${minutes} 分钟") }
                    }
                    if (remaining > 0L) TextButton(onClick = { model.setSleepTimer(0) }) { Text("取消定时") }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("完成") } },
    )
}

@Composable
private fun HandoffSettings(model: CodaModel, dismiss: () -> Unit) {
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
private fun SourceSettings(model: CodaModel, dismiss: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    val pickSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::importCustomFile)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("自定义音源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("只启用你信任的 LX 音源。官方播放地址不可用时，启用的脚本可联网查询当前歌曲。")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启用音源", Modifier.weight(1f))
                    Switch(model.customEnabled, model::changeCustomSource, enabled = model.customAvailable && !model.customWorking)
                }
                TextButton(onClick = { pickSource.launch(arrayOf("*/*")) }, enabled = !model.customWorking) {
                    Text("从文件导入")
                }
                OutlinedTextField(value = url, onValueChange = { if (it.length <= 2048) url = it },
                    label = { Text("HTTPS 音源链接") }, singleLine = true, enabled = !model.customWorking)
                TextButton(onClick = { model.importCustomUrl(url) }, enabled = url.isNotBlank() && !model.customWorking) {
                    Text("从链接导入")
                }
                if (model.customAvailable) TextButton(onClick = model::removeCustomSource, enabled = !model.customWorking) {
                    Text("移除音源")
                }
                if (model.customWorking) CircularProgressIndicator(Modifier.size(24.dp))
                model.customError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("返回") } },
    )
}

@Composable
private fun AccountDialog(
    model: CodaModel, provider: MusicProvider, openCollection: (CatalogEntry) -> Unit,
    onSignOut: () -> Unit, dismiss: () -> Unit,
) {
    val netease = provider == MusicProvider.Netease
    val qishui = provider == MusicProvider.Qishui
    val context = LocalContext.current
    val external = model.providerAccounts[provider] ?: ProviderAccountState()
    val profile = if (netease) model.account?.nickname else external.nickname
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
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
    var actions by remember { mutableStateOf(false) }
    var choosePlaylist by remember { mutableStateOf(false) }
    if (choosePlaylist) {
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
    Row(
        Modifier.fillMaxWidth().then(rowStyle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track, Modifier.size(if (libraryStyle) 48.dp else 44.dp), pixels = 128)
        SongText(track, Modifier.weight(1f).padding(start = 12.dp), libraryStyle, selected)
        if (libraryStyle && selected) PlayingIndicator(model.playing, Modifier.padding(start = 8.dp))
        else if (track.duration > 0) Text(timeText(track.duration), fontSize = if (libraryStyle) 13.sp else 12.sp,
            color = colors.onSurfaceVariant.copy(alpha = if (libraryStyle) .74f else 1f), modifier = Modifier.padding(start = 8.dp))
        Box {
            if (!libraryStyle) IconButton(onClick = { actions = true }, modifier = Modifier.size(36.dp)) {
                Icon(PlayerIcons.More, "歌曲操作", Modifier.size(20.dp))
            }
            DropdownMenu(expanded = actions, onDismissRequest = { actions = false }) {
                val favorite = model.favorites.any { it.id == track.id }
                DropdownMenuItem(text = { Text(if (favorite) "取消收藏" else "收藏歌曲") }, onClick = {
                    actions = false
                    model.favorite(track)
                })
                DropdownMenuItem(text = { Text("下一首播放") }, onClick = {
                    actions = false
                    model.playNext(track)
                })
                DropdownMenuItem(text = { Text("加入待播") }, onClick = {
                    actions = false
                    model.append(track)
                })
                val neteaseID = track.id.toLongOrNull()
                if (neteaseID != null && model.account != null) {
                    val liked = neteaseID in model.cloudLikedIDs
                    DropdownMenuItem(text = { Text(if (liked) "取消网易云喜欢" else "加入网易云喜欢") },
                        enabled = !model.cloudLibraryUpdating, onClick = {
                            actions = false
                            model.toggleCloudLike(track)
                        })
                    DropdownMenuItem(text = { Text("加入网易云歌单") }, enabled = !model.cloudLibraryUpdating, onClick = {
                        actions = false
                        choosePlaylist = true
                    })
                }
                if (model.canDownload(track)) {
                    val work = model.downloads[track.id]
                    val downloaded = model.downloaded.any { it.id == track.id }
                    val active = work?.state?.isFinished == false
                    val label = when {
                        downloaded -> "删除下载"
                        active -> "取消下载（${work?.progress?.getInt("percent", 0) ?: 0}%）"
                        work?.state == WorkInfo.State.FAILED -> "重试下载"
                        else -> "下载到本地（无线网络）"
                    }
                    DropdownMenuItem(text = {
                        Column {
                            Text(label)
                            if (work?.state == WorkInfo.State.FAILED && !downloaded) {
                                Text(work.outputData.getString("message") ?: "下载失败", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }, onClick = {
                        actions = false
                        when {
                            downloaded -> model.removeDownload(track)
                            active -> model.cancelDownload(track)
                            else -> model.download(track)
                        }
                    })
                }
                if (remove != null) DropdownMenuItem(text = { Text(removeLabel) }, onClick = {
                    actions = false
                    remove()
                })
            }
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
internal fun LyricsPanel(model: CodaModel, track: Track?) {
    val timing = model.position + model.lyricOffset
    val active = Lyrics.activeIndex(model.lyrics, timing)
    var offsetMenu by remember(track?.id) { mutableStateOf(false) }
    var sourceMenu by remember(track?.id) { mutableStateOf(false) }
    if (track != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box {
                TextButton(onClick = { sourceMenu = true }) { Text(model.lyricSource.label) }
                DropdownMenu(expanded = sourceMenu, onDismissRequest = { sourceMenu = false }) {
                    LyricSource.entries.filter { it != LyricSource.Qishui || track.id.startsWith("qishui:") }.forEach { source ->
                        DropdownMenuItem(text = { Text(source.label) }, onClick = {
                            sourceMenu = false
                            model.changeLyricSource(track, source)
                        })
                    }
                }
            }
            TextButton(onClick = { offsetMenu = true }) { Text("调整歌词时间") }
        }
    }
    if (offsetMenu) AlertDialog(
        onDismissRequest = { offsetMenu = false },
        title = { Text("调整歌词时间") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(String.format(Locale.ROOT, "%+.1f 秒", model.lyricOffset / 1000.0))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { model.changeLyricOffset(model.lyricOffset - 100) }) { Text("延后") }
                    OutlinedButton(onClick = { model.changeLyricOffset(model.lyricOffset + 100) }) { Text("提前") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { offsetMenu = false }) { Text("完成") } },
        dismissButton = { TextButton(onClick = { model.changeLyricOffset(0) }) { Text("重置") } },
    )
    if (model.lyrics.isNotEmpty()) model.lyricsError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    val state = rememberLazyListState()
    LaunchedEffect(active, model.lyrics) {
        if (active >= 0) state.animateScrollToItem((active - 1).coerceAtLeast(0))
    }
    when {
        model.loadingLyrics -> CenterMessage { CircularProgressIndicator(Modifier.size(28.dp)) }
        model.lyricsError != null && model.lyrics.isEmpty() -> CenterMessage {
            Text(model.lyricsError.orEmpty())
            TextButton(onClick = { model.loadLyrics(track, retry = true) }) { Text("重试") }
        }
        model.lyrics.isEmpty() -> CenterMessage { Text("暂无同步歌词", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else -> LazyColumn(state = state, contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp)) {
            itemsIndexed(model.lyrics) { index, line ->
                Column(Modifier.fillMaxWidth().clickable { model.seek((line.time - model.lyricOffset).coerceAtLeast(0L)) }.padding(vertical = 9.dp)) {
                    val muted = MaterialTheme.colorScheme.onSurfaceVariant
                    val highlighted = Color.White
                    if (index == active && line.syllables.isNotEmpty()) {
                        val annotated = buildAnnotatedString {
                            line.syllables.forEach { unit ->
                                withStyle(SpanStyle(color = if (unit.time <= timing) highlighted else muted)) {
                                    append(unit.text)
                                }
                            }
                        }
                        Text(annotated, fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Text(line.text, fontSize = 28.sp, lineHeight = 35.sp,
                            fontWeight = if (index == active) FontWeight.Bold else FontWeight.Normal,
                            color = if (index == active) highlighted else muted)
                    }
                    if (model.showRomanization) line.romanization?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (model.showTranslation) line.translation?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
internal fun CommentsPanel(model: CodaModel, track: Track?) {
    if (track == null || track.localUri != null) {
        CenterMessage { Text("本地歌曲没有平台评论") }
        return
    }
    var hot by rememberSaveable { mutableStateOf(false) }
    var editor by rememberSaveable(track.id) { mutableStateOf("") }
    var replying by remember(track.id) { mutableStateOf<SongComment?>(null) }
    var deleting by remember(track.id) { mutableStateOf<SongComment?>(null) }
    val editable = track.id.toLongOrNull() != null && model.account != null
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
    if (!track.id.startsWith("kugou:")) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!hot, { hot = false }, label = { Text("最新") })
        FilterChip(hot, { hot = true }, label = { Text("热门") })
    }
    Column(Modifier.fillMaxSize()) {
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
        }
    }
}

internal fun timeText(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
