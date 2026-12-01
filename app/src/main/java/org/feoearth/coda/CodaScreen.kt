package org.feoearth.coda

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.work.WorkInfo
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import java.util.Locale

private enum class Destination(val label: String) {
    Search("搜索"), Discovery("推荐"), Charts("排行"), Favorites("收藏"), Local("本地")
}

@Composable
fun CodaScreen(model: CodaModel) {
    var destination by rememberSaveable { mutableStateOf(Destination.Search) }
    var kind by rememberSaveable { mutableStateOf(CatalogKind.Songs) }
    var favoritesPanel by rememberSaveable { mutableStateOf("喜欢") }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var localPanel by rememberSaveable { mutableStateOf("文件") }
    var provider by rememberSaveable { mutableStateOf(MusicProvider.Netease) }
    var showAccount by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::importAudio)
    val focusManager = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    val window = LocalView.current
    DisposableEffect(window, expanded, model.stayAwake) {
        if (expanded && model.stayAwake) window.keepScreenOn = true
        onDispose { window.keepScreenOn = false }
    }
    LaunchedEffect(model.cloudLibraryStatus) {
        model.cloudLibraryStatus?.let { snackbar.showSnackbar(it) }
    }
    val submit = { focusManager.clearFocus(); model.search(search, kind, provider) }
    BackHandler(expanded || model.collection != null) {
        if (expanded) expanded = false else model.closeCollection()
    }
    LaunchedEffect(destination, provider) { if (destination == Destination.Charts) model.loadCharts(provider) }
    LaunchedEffect(model.playing, expanded) {
        while (model.playing || expanded) {
            model.updatePosition()
            delay(if (expanded) 200 else 500)
        }
    }

    if (showSettings) PlaybackSettings(model) { showSettings = false }
    if (showAccount) {
        AccountDialog(model, provider) {
            showAccount = false
            if (provider == MusicProvider.Netease) model.cancelLogin() else model.cancelProviderLogin(provider)
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { if (!expanded) MiniPlayer(model) { expanded = true } },
    ) { padding ->
        if (expanded) {
            PlayerScreen(model, Modifier.padding(padding)) { expanded = false }
        } else if (model.collection != null) {
            CollectionScreen(model, Modifier.padding(padding))
        } else {
            Column(
                Modifier.padding(padding).fillMaxSize(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Coda", fontWeight = FontWeight.Bold, fontSize = 38.sp, letterSpacing = (-1.8).sp)
                    Spacer(Modifier.weight(1f))
                    when (provider) {
                        MusicProvider.Netease -> TextButton(onClick = { showAccount = true }) {
                            Text(model.account?.nickname ?: "网易云账号", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        MusicProvider.Bodian, MusicProvider.Kugou, MusicProvider.Qishui, MusicProvider.QQ -> TextButton(onClick = { showAccount = true }) {
                            Text(model.providerAccounts[provider]?.nickname ?: "${provider.label}账号",
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "设置") }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Destination.entries.forEach { tab ->
                        FilterChip(
                            selected = destination == tab,
                            onClick = { focusManager.clearFocus(); destination = tab },
                            label = { Text(tab.label) },
                        )
                    }
                }
                if (destination == Destination.Search || destination == Destination.Charts) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MusicProvider.entries.forEach { item ->
                            FilterChip(
                                selected = provider == item,
                                onClick = {
                                    provider = item
                                    if (!item.hasCollections) kind = CatalogKind.Songs
                                    val query = search.ifBlank { model.submitted }
                                    if (query.isNotBlank() && item != MusicProvider.Qishui) model.search(query, kind, provider)
                                },
                                label = { Text(item.label) },
                            )
                        }
                    }
                }
                if (destination == Destination.Search && provider == MusicProvider.Qishui) {
                    CenterMessage {
                        Text("从汽水音乐排行榜浏览歌曲")
                        TextButton(onClick = { destination = Destination.Charts }) { Text("打开排行榜") }
                    }
                    return@Column
                }
                if (destination == Destination.Search) {
                    OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                        placeholder = { Text("搜索${provider.label}") },
                        leadingIcon = { IconButton(onClick = submit, enabled = search.isNotBlank()) {
                            Icon(Icons.Default.Search, "搜索")
                        } },
                        trailingIcon = {
                            if (search.isNotEmpty()) IconButton(onClick = { search = "" }) {
                                Icon(Icons.Default.Close, "清空搜索框")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit() }),
                        singleLine = true, shape = RoundedCornerShape(18.dp),
                    )
                }
                if (destination == Destination.Search && provider.hasCollections) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CatalogKind.entries.forEach { category ->
                            FilterChip(
                                selected = kind == category,
                                onClick = {
                                    kind = category
                                    if (search.isNotBlank()) model.search(search, category, provider)
                                },
                                label = { Text(category.label) },
                            )
                        }
                    }
                }
                if (destination == Destination.Local) {
                    Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf("文件", "下载").forEach { tab ->
                            FilterChip(localPanel == tab, { localPanel = tab }, label = { Text(tab) })
                        }
                    }
                    if (localPanel == "下载") {
                        DownloadsScreen(model)
                        return@Column
                    }
                    if (localPanel == "文件") {
                        Button(
                            onClick = { picker.launch(arrayOf("audio/*")) },
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                        ) {
                            Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                            Text("导入音频", Modifier.padding(start = 6.dp))
                        }
                        model.libraryError?.let { Text(it, Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.error) }
                    }
                }
                if (destination == Destination.Discovery) {
                    DiscoveryScreen(model)
                    return@Column
                }
                if (destination == Destination.Favorites) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("喜欢", "最近播放").forEach { item ->
                            FilterChip(favoritesPanel == item, { favoritesPanel = item }, label = { Text(item) })
                        }
                        if (favoritesPanel == "最近播放" && model.history.isNotEmpty()) {
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = model::clearHistory) { Text("清空") }
                        }
                    }
                }
                val tracks = when (destination) {
                    Destination.Search -> model.results
                    Destination.Charts, Destination.Discovery -> emptyList()
                    Destination.Favorites -> if (favoritesPanel == "最近播放") model.history else model.favorites
                    Destination.Local -> model.local
                }
                when {
                    destination == Destination.Search && model.searching ->
                        CenterMessage { CircularProgressIndicator(Modifier.size(32.dp)) }
                    destination == Destination.Search && model.searchError != null -> CenterMessage {
                        Text(model.searchError.orEmpty())
                        TextButton(onClick = { model.search(model.submitted, kind, provider) }) { Text("重试") }
                    }
                    destination == Destination.Charts && model.loadingCharts ->
                        CenterMessage { CircularProgressIndicator(Modifier.size(32.dp)) }
                    destination == Destination.Charts && model.chartError -> CenterMessage {
                        Text("排行榜加载失败")
                        TextButton(onClick = { model.loadCharts(provider) }) { Text("重试") }
                    }
                    destination == Destination.Charts && model.charts.isNotEmpty() -> CatalogList(model.charts, model)
                    destination == Destination.Search && model.entries.isNotEmpty() -> CatalogList(model.entries, model)
                    tracks.isEmpty() -> CenterMessage {
                        Text(when (destination) {
                            Destination.Search -> if (model.submitted.isBlank()) "输入歌曲或歌手名称" else "未找到相关歌曲"
                            Destination.Charts -> "暂无排行榜"
                            Destination.Discovery -> "暂无推荐"
                            Destination.Favorites -> if (favoritesPanel == "最近播放") "暂无播放记录" else "收藏的歌曲会出现在这里"
                            Destination.Local -> when {
                                localPanel == "文件" -> "导入设备上的音频文件，随时播放"
                                model.account == null -> "登录网易云音乐后查看下载"
                                else -> "暂无已完成的下载"
                            }
                        }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> key(destination, model.submitted) {
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                            itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                                TrackRow(track, model, { model.play(tracks, index) },
                                    if (destination == Destination.Local && localPanel == "文件") ({ model.removeLocal(track) }) else null)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackSettings(model: CodaModel, dismiss: () -> Unit) {
    var sources by remember { mutableStateOf(false) }
    var sync by remember { mutableStateOf(false) }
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
                            enabled = !model.handoffWorking && model.account != null && model.current != null) {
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
private fun AccountDialog(model: CodaModel, provider: MusicProvider, dismiss: () -> Unit) {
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
                                    model.openCollection(entry)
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
private fun DiscoveryScreen(model: CodaModel) {
    var mode by rememberSaveable { mutableStateOf("歌单推荐") }
    val loggedIn = model.account != null
    LaunchedEffect(mode, loggedIn) {
        if (!loggedIn && mode != "歌单推荐") mode = "歌单推荐" else model.loadDiscovery(mode)
    }
    val state = model.discovery
    Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("歌单推荐", "每日推荐", "私人 FM").forEach { item ->
            FilterChip(selected = mode == item, onClick = { mode = item }, label = { Text(item) },
                enabled = item == "歌单推荐" || loggedIn)
        }
    }
    when {
        state.loading -> CenterMessage { CircularProgressIndicator(Modifier.size(30.dp)) }
        state.error != null -> CenterMessage {
            Text(state.error)
            TextButton(onClick = { model.loadDiscovery(mode) }) { Text("重试") }
        }
        state.entries.isNotEmpty() -> CatalogList(state.entries, model)
        state.tracks.isNotEmpty() -> Column(Modifier.padding(horizontal = 16.dp)) {
            Button(onClick = { model.play(state.tracks, 0) }) { Text("播放全部") }
            LazyColumn {
                itemsIndexed(state.tracks, key = { _, track -> track.id }) { index, track ->
                    TrackRow(track, model, { model.play(state.tracks, index) })
                }
            }
        }
        else -> CenterMessage { Text("暂无推荐") }
    }
}

@Composable
private fun CatalogList(entries: List<CatalogEntry>, model: CodaModel) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp)) {
        itemsIndexed(entries, key = { _, entry -> entry.id }) { _, entry ->
            val track = entry.displayTrack()
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .clickable { model.openCollection(entry) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(track, Modifier.size(50.dp))
                SongText(track, Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun CollectionScreen(model: CodaModel, modifier: Modifier) {
    val entry = model.collection ?: return
    var confirmDelete by remember(entry) { mutableStateOf(false) }
    var batchDownload by remember(entry) { mutableStateOf(false) }
    if (batchDownload) {
        val tracks = model.collectionTracks.filter(model::canDownload)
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
            model.deleteCloudPlaylist(entry)
        }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = model::closeCollection) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            Text(if (entry.isChart) "排行榜" else entry.kind.label,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (editable) TextButton(onClick = { confirmDelete = true }, enabled = !model.cloudLibraryUpdating) {
                Text("删除歌单", color = MaterialTheme.colorScheme.error)
            }
        }
        if (editable) model.cloudLibraryStatus?.let { Text(it, Modifier.padding(horizontal = 8.dp)) }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(entry.displayTrack(), Modifier.size(78.dp))
            SongText(entry.displayTrack(), Modifier.padding(start = 14.dp))
        }
        when {
            model.loadingCollection -> CenterMessage { CircularProgressIndicator(Modifier.size(28.dp)) }
            model.collectionError -> CenterMessage {
                Text("曲目加载失败")
                TextButton(onClick = { model.openCollection(entry) }) { Text("重试") }
            }
            model.collectionTracks.isEmpty() -> CenterMessage { Text("暂无歌曲") }
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { model.play(model.collectionTracks, 0) }) { Text("播放全部") }
                    if (model.collectionTracks.any(model::canDownload)) {
                        OutlinedButton(onClick = { batchDownload = true }) { Text("下载全部") }
                    }
                }
                LazyColumn {
                    itemsIndexed(model.collectionTracks, key = { _, track -> track.id }) { index, track ->
                        TrackRow(track, model, { model.play(model.collectionTracks, index) },
                            remove = if (editable) ({ model.changeCloudPlaylist(entry, track, add = false) }) else null,
                            removeLabel = "从歌单移除")
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadsScreen(model: CodaModel) {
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
private fun TrackRow(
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
            .clickable(onClick = play).padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track, Modifier.size(48.dp))
        SongText(track, Modifier.weight(1f).padding(start = 12.dp))
        Box {
            IconButton(onClick = { actions = true }) { Icon(Icons.Default.MoreVert, "歌曲操作") }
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
private fun SongText(track: Track, modifier: Modifier = Modifier) {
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
private fun Artwork(track: Track, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text("♪", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        if (track.artwork != null) AsyncImage(
            model = track.artwork, contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun MiniPlayer(model: CodaModel, open: () -> Unit) {
    val track = model.current ?: return
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, tonalElevation = 5.dp) {
        Column(Modifier.navigationBarsPadding()) {
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(track, Modifier.size(44.dp))
                SongText(track, Modifier.weight(1f).padding(start = 12.dp))
                PlayButton(model)
                TextButton(onClick = model::next) { Text("下一首") }
            }
            model.playbackError?.let { Text(it, Modifier.padding(start = 16.dp, bottom = 8.dp), color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun PlayButton(model: CodaModel) {
    IconButton(onClick = model::togglePlay) {
        when {
            model.buffering -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            model.playing -> Text("▮▮", color = MaterialTheme.colorScheme.primary, fontSize = 18.sp)
            else -> Icon(Icons.Default.PlayArrow, "播放", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun PlayerScreen(model: CodaModel, modifier: Modifier, close: () -> Unit) {
    var panel by rememberSaveable { mutableStateOf("封面") }
    val track = model.current
    LaunchedEffect(track?.id, panel) { if (panel == "歌词") model.loadLyrics(track) }
    Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            Text("正在播放", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (track != null) {
                val favorite = model.favorites.any { it.id == track.id }
                IconButton(onClick = { model.favorite(track) }) {
                    Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        if (favorite) "取消收藏" else "收藏", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (track != null) Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track, Modifier.size(68.dp))
            SongText(track, Modifier.weight(1f).padding(start = 16.dp))
        }
        SeekBar(model)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = model::previous) { Text("上一首") }
            PlayButton(model)
            TextButton(onClick = model::next) { Text("下一首") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = model::cycleRepeat) {
                Text(when (model.repeatMode) {
                    Player.REPEAT_MODE_ONE -> "单曲循环"
                    Player.REPEAT_MODE_ALL -> "列表循环"
                    else -> "顺序播放"
                })
            }
            TextButton(onClick = model::toggleShuffle) { Text(if (model.shuffle) "随机开启" else "随机关闭") }
        }
        model.playbackError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("封面", "歌词", "待播", "评论").forEach { tab ->
                FilterChip(selected = panel == tab, onClick = { panel = tab }, label = { Text(tab) })
            }
        }
        when (panel) {
            "待播" -> QueuePanel(model)
            "评论" -> CommentsPanel(model, track)
            "歌词" -> LyricsPanel(model, track)
            else -> if (track != null) BoxWithConstraints(
                Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
            ) {
                Artwork(track, Modifier.size(minOf(maxWidth, maxHeight, 290.dp)).padding(12.dp))
            }
        }
    }
}

@Composable
private fun SeekBar(model: CodaModel) {
    var seeking by remember(model.current?.id) { mutableStateOf<Float?>(null) }
    val limit = model.duration.coerceAtLeast(1)
    Slider(
        value = seeking ?: (model.position.toDouble() / limit).toFloat().coerceIn(0f, 1f),
        onValueChange = { seeking = it },
        onValueChangeFinished = { seeking?.let { model.seek((it * limit).toLong()) }; seeking = null },
        enabled = model.duration > 0L,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(timeText(seeking?.let { (it * limit).toLong() } ?: model.position), style = MaterialTheme.typography.labelSmall)
        Text(timeText(model.duration), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun LyricsPanel(model: CodaModel, track: Track?) {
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
                    val highlighted = MaterialTheme.colorScheme.primary
                    if (index == active && line.syllables.isNotEmpty()) {
                        val annotated = buildAnnotatedString {
                            line.syllables.forEach { unit ->
                                withStyle(SpanStyle(color = if (unit.time <= timing) highlighted else muted)) {
                                    append(unit.text)
                                }
                            }
                        }
                        Text(annotated, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Text(line.text, fontSize = 20.sp,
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
private fun CommentsPanel(model: CodaModel, track: Track?) {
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

@Composable
private fun QueuePanel(model: CodaModel) {
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        itemsIndexed(model.queue) { index, track ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(if (index == model.queueIndex) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                    .clickable { model.seekQueue(index) }.padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(track, Modifier.size(40.dp))
                SongText(track, Modifier.weight(1f).padding(start = 12.dp))
                var menu by remember(index, track.id) { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "待播操作") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("上移") }, enabled = index > 0, onClick = {
                            menu = false
                            model.moveInQueue(index, index - 1)
                        })
                        DropdownMenuItem(text = { Text("下移") }, enabled = index < model.queue.lastIndex, onClick = {
                            menu = false
                            model.moveInQueue(index, index + 1)
                        })
                        DropdownMenuItem(text = { Text("移出待播") }, onClick = {
                            menu = false
                            model.removeFromQueue(index)
                        })
                    }
                }
            }
        }
    }
}

private fun timeText(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
