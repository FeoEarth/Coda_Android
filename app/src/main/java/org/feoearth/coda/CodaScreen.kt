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
    var kind by rememberSaveable { mutableStateOf(CatalogKind.Songs) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showAccount by rememberSaveable { mutableStateOf(false) }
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
    val dockHaze = rememberHazeState(blurEnabled = true)
    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val immersive = expanded || route.collection != null
    SideEffect {
        activity?.window?.let { window ->
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = !dark && !immersive
            bars.isAppearanceLightNavigationBars = !dark && !immersive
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
            kind = CatalogKind.Songs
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
    LaunchedEffect(tab, query, kind, provider) {
        if (tab == PhoneTab.Explore) {
            if (query.isBlank() || provider == MusicProvider.Qishui) model.clearSearch() else {
                delay(400)
                model.search(query, kind, provider)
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
    if (showSettings) PlaybackSettings(model) { showSettings = false }
    val openCollection: (CatalogEntry) -> Unit = { entry ->
        focus.clearFocus()
        navigation = navigation.replace(navigation.current.copy(collection = entry, ancestors = null))
    }
    if (showAccount) AccountDialog(model, provider, openCollection, onSignOut = {
        navigation = navigation.copy(destinations = emptyMap())
    }) {
        showAccount = false
        if (provider == MusicProvider.Netease) model.cancelLogin() else model.cancelProviderLogin(provider)
    }
    val keyboardVisible = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val selectTab: (PhoneTab) -> Unit = {
        focus.clearFocus()
        navigation = navigation.select(it)
    }
    val selectProvider: (MusicProvider) -> Unit = {
        if (provider != it) navigation = navigation.copy(destinations = emptyMap())
        if (!it.hasCollections) kind = CatalogKind.Songs
        model.selectProvider(it)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidebar = maxWidth >= 720.dp && maxHeight >= 480.dp
        Scaffold(
            modifier = if (expanded) Modifier.clearAndSetSemantics {} else Modifier,
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!keyboardVisible) PhoneDock(model, dockHaze, tab, onTab = selectTab,
                    openPlayer = { if (model.current != null) expanded = true }, onPlayerBounds = { playerSource = it },
                    showTabs = !sidebar)
            },
        ) { padding ->
            val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
            Row(Modifier.fillMaxSize().hazeSource(dockHaze)) {
                if (sidebar) {
                    TabletNavigation(tab, provider, selectTab, selectProvider,
                        onAccount = { showAccount = true }, onSettings = { showSettings = true },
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
                    }, contentKey = { it.collectionStateKey ?: "${it.tab}/${it.page}" }) { destination ->
                        val bottom = padding.calculateBottomPadding()
                        val entry = destination.collection
                        val semanticVisibility = if (destination != route) Modifier.clearAndSetSemantics {} else Modifier
                        if (entry != null) {
                            val origin = destination.ancestors?.lastOrNull()?.title ?: destination.page?.title
                                ?: if (destination.tab == PhoneTab.Explore && query.isNotBlank()) {
                                "搜索：${query.trim()}"
                            } else destination.tab.title
                            pageStates.SaveableStateProvider(requireNotNull(destination.collectionStateKey)) {
                                CollectionScreen(model, entry, semanticVisibility.fillMaxSize(), bottom, origin, back,
                                    onAccount = { showAccount = true }, onDeleted = { navigation = navigation.remove(it) },
                                    openRelated = { related ->
                                        focus.clearFocus()
                                        navigation = navigation.replace(destination.openRelated(related))
                                    })
                            }
                        } else Box(semanticVisibility.fillMaxSize().background(MaterialTheme.colorScheme.background)
                            .statusBarsPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
                            PhonePages(model, pageStates, destination.tab, destination.page, query, kind, bottom, searchKeywords,
                                onPage = {
                                    focus.clearFocus()
                                    navigation = navigation.replace(destination.copy(page = it))
                                }, onCollection = openCollection, onBack = back,
                                onQuery = { query = it }, onKind = { kind = it }, onSubmit = { keyword ->
                                    focus.clearFocus()
                                    query = keyword
                                    if (keyword.isNotBlank() && provider != MusicProvider.Qishui) {
                                        model.search(keyword, kind, provider)
                                    }
                                }, onProvider = selectProvider, onAccount = { showAccount = true }, onSettings = { showSettings = true })
                        }
                    }
                }
            }
        }
        PlayerPresentation(model, expanded, if (keyboardVisible) null else playerSource) { expanded = false }
    }
}

@Composable
private fun PlaybackSettings(model: CodaModel, dismiss: () -> Unit) {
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
        title = { Text("播放设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
private fun CreateCloudPlaylistDialog(model: CodaModel, dismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var isPrivate by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("新建网易云歌单") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { if (it.length <= 100) name = it },
                    label = { Text("名称") }, singleLine = true)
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
private fun CollectionScreen(
    model: CodaModel, entry: CatalogEntry, modifier: Modifier, bottom: androidx.compose.ui.unit.Dp,
    origin: String, back: () -> Unit, onAccount: () -> Unit, onDeleted: (CatalogEntry) -> Unit,
    openRelated: (CatalogEntry) -> Unit,
) {
    val subscriptionKind = entry.kind.takeIf {
        entry.provider == MusicProvider.Netease && (it == CatalogKind.Albums || it == CatalogKind.Artists)
    }
    LaunchedEffect(subscriptionKind, model.subscriptionSessionVersion) {
        if (subscriptionKind != null) model.loadSubscriptions(subscriptionKind)
    }
    val content = model.collectionContent(entry)
    var confirmDelete by remember(entry) { mutableStateOf(false) }
    var batchDownload by remember(entry) { mutableStateOf(false) }
    if (batchDownload) {
        val tracks = content.tracks.filter(model::canDownload)
            .filterNot { track -> model.downloaded.any { it.id == track.id } }
        AlertDialog(
            onDismissRequest = { batchDownload = false },
            title = { Text("下载 ${tracks.size} 首歌曲？") },
            text = { Text("下载将在非计量网络上进行。") },
            confirmButton = { TextButton(enabled = tracks.isNotEmpty(), onClick = {
                batchDownload = false
                model.downloadAll(tracks)
            }) { Text("下载") } },
            dismissButton = { TextButton(onClick = { batchDownload = false }) { Text("取消") } },
        )
    }
    val editable = model.account != null && entry.provider == MusicProvider.Netease && entry.owned && !entry.likedList
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("删除网易云歌单？") },
        text = { Text(entry.title) },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            model.deleteCloudPlaylist(entry, onDeleted)
        }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
    var filter by rememberSaveable(entry.provider, entry.kind, entry.id) { mutableStateOf("") }
    val tracks = remember(content.tracks, filter) {
        val text = filter.trim()
        if (text.isEmpty()) content.tracks
        else content.tracks.filter { it.title.contains(text, true) || it.artist.contains(text, true) }
    }
    val focus = LocalFocusManager.current
    MaterialTheme(colorScheme = CodaNight) {
        Surface(modifier, color = Color.Black, contentColor = Color.White) {
            Box(contentAlignment = Alignment.TopCenter) {
                ArtworkBackdrop(entry.artwork)
                Column(Modifier.widthIn(max = 700.dp).fillMaxSize().statusBarsPadding().imePadding()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BackLabel(origin, back)
                        Spacer(Modifier.weight(1f))
                        if (subscriptionKind != null) {
                            val savedItems = model.subscriptionContent(subscriptionKind)
                            val saved = savedItems.entries.any { it.id == entry.id }
                            val action = if (subscriptionKind == CatalogKind.Albums) "收藏专辑" else "关注歌手"
                            val label = when {
                                model.account == null -> "登录后$action"
                                savedItems.loading -> "正在查询…"
                                savedItems.error != null -> "重试查询"
                                saved -> "取消$action"
                                else -> action
                            }
                            TextButton(enabled = !savedItems.loading && !model.cloudLibraryUpdating, onClick = {
                                when {
                                    model.account == null -> onAccount()
                                    savedItems.error != null -> model.loadSubscriptions(subscriptionKind, refresh = true)
                                    else -> model.toggleSubscription(entry)
                                }
                            }) { Text(label) }
                        }
                        if (model.canSubscribePlaylist(entry)) {
                            val label = when {
                                model.account == null -> "登录后收藏歌单"
                                !model.cloudPlaylistsReady -> "查询收藏状态"
                                model.isPlaylistSubscribed(entry) -> "取消收藏歌单"
                                else -> "收藏歌单"
                            }
                            TextButton(enabled = !model.cloudLibraryUpdating, onClick = {
                                when {
                                    model.account == null -> onAccount()
                                    !model.cloudPlaylistsReady -> model.refreshCloudPlaylists()
                                    else -> model.togglePlaylistSubscription(entry)
                                }
                            }) { Text(label) }
                        }
                        if (editable) TextButton(onClick = { confirmDelete = true }, enabled = !model.cloudLibraryUpdating) {
                            Text("删除歌单")
                        }
                    }
                    LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottom + 16.dp)) {
                        item {
                            SearchField(filter, { filter = it }, "在曲目中搜索", { focus.clearFocus() })
                            Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Artwork(entry.displayTrack(), Modifier.widthIn(max = 400.dp).fillMaxWidth(.72f).aspectRatio(1f), 14.dp, 768)
                                Text(entry.title, Modifier.padding(top = 15.dp), fontSize = 22.sp, lineHeight = 27.sp,
                                    fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                if (entry.subtitle.isNotBlank()) MutedText(entry.subtitle)
                                if (content.tracks.isNotEmpty()) {
                                    Text("${content.tracks.size} 首歌曲", color = Color.White.copy(alpha = .66f),
                                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(onClick = { model.play(content.tracks, 0) },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                                            Icon(Icons.Default.PlayArrow, null); Text("播放全部")
                                        }
                                        if (content.tracks.any(model::canDownload)) OutlinedButton(onClick = { batchDownload = true }) {
                                            Text("下载全部", color = Color.White)
                                        }
                                    }
                                }
                            }
                            if (editable) model.cloudLibraryStatus?.let { MutedText(it) }
                        }
                        if (entry.hasArtistDiscography && filter.isBlank()) {
                            item { ArtistDiscography(model.artistAlbumContent(entry), openRelated) {
                                model.loadArtistAlbums(entry, more = true)
                            } }
                        }
                        if (content.error != null) item {
                            TextButton(onClick = { model.loadCollection(entry, refresh = true) }) { Text("曲目加载失败，重试") }
                        }
                        when {
                            content.loading && content.tracks.isEmpty() -> item { CenterMessage { CircularProgressIndicator(Modifier.size(28.dp)) } }
                            tracks.isEmpty() && content.error == null -> item { MutedText(if (filter.isBlank()) "暂无歌曲" else "没有找到相关曲目") }
                            else -> itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                                TrackRow(track, model, { model.play(tracks, index) },
                                    remove = if (editable) ({ model.changeCloudPlaylist(entry, track, add = false) }) else null,
                                    removeLabel = "从歌单移除")
                            }
                        }
                    }
                }
            }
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
private fun CenterMessage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally, content = content,
    )
}

@Composable
private fun ArtistDiscography(state: ArtistAlbumState, open: (CatalogEntry) -> Unit, loadMore: () -> Unit) {
    SectionTitle("专辑")
    if (state.entries.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(state.entries, key = { _, entry -> entry.remoteKey ?: entry.id.toString() }) { _, album ->
                Column(Modifier.width(120.dp).clip(RoundedCornerShape(10.dp)).clickable { open(album) }) {
                    Artwork(album.displayTrack(), Modifier.size(120.dp), 10.dp)
                    Text(album.title, Modifier.padding(top = 6.dp), fontSize = 14.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    when {
        state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error -> TextButton(onClick = loadMore) { Text("专辑加载失败，重试") }
        state.next != null -> TextButton(onClick = loadMore) { Text("加载更多专辑") }
        state.entries.isEmpty() -> MutedText("暂无专辑")
    }
    SectionTitle("歌曲")
}

@Composable
internal fun TrackRow(
    track: Track, model: CodaModel, play: () -> Unit, remove: (() -> Unit)? = null,
    removeLabel: String = "从本地列表移除",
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
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .clickable(onClick = play).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track, Modifier.size(44.dp), pixels = 128)
        SongText(track, Modifier.weight(1f).padding(start = 12.dp))
        if (track.duration > 0) Text(timeText(track.duration), fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        Box {
            IconButton(onClick = { actions = true }, modifier = Modifier.size(36.dp)) { Icon(PlayerIcons.More, "歌曲操作", Modifier.size(20.dp)) }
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
internal fun SongText(track: Track, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
        val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ")
        if (subtitle.isNotEmpty()) Text(
            subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun Artwork(track: Track, modifier: Modifier = Modifier, radius: androidx.compose.ui.unit.Dp = 6.dp, pixels: Int = 384) {
    Box(
        modifier.drawWithCache {
            // Clip the pixels when recording the backdrop too. Android 9 can lose layer outlines on replay.
            val corners = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(radius.toPx()))) }
            onDrawWithContent { clipPath(corners) { this@onDrawWithContent.drawContent() } }
        }.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(PlayerIcons.Note, null, Modifier.fillMaxSize(.38f), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .38f))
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
