package org.feoearth.coda

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalFocusManager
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
    Search("搜索"), Charts("排行"), Favorites("收藏"), Local("本地")
}

@Composable
fun CodaScreen(model: CodaModel) {
    var destination by rememberSaveable { mutableStateOf(Destination.Search) }
    var kind by rememberSaveable { mutableStateOf(CatalogKind.Songs) }
    var localPanel by rememberSaveable { mutableStateOf("文件") }
    var qq by rememberSaveable { mutableStateOf(false) }
    var showAccount by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::importAudio)
    val focusManager = LocalFocusManager.current
    val submit = { focusManager.clearFocus(); model.search(search, kind, qq) }
    BackHandler(expanded || model.collection != null) {
        if (expanded) expanded = false else model.closeCollection()
    }
    LaunchedEffect(destination) { if (destination == Destination.Charts) model.loadCharts() }
    LaunchedEffect(model.playing, expanded) {
        while (model.playing || expanded) {
            model.updatePosition()
            delay(if (expanded) 200 else 500)
        }
    }

    if (showAccount) {
        AccountDialog(model) { showAccount = false; model.cancelLogin() }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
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
                    TextButton(onClick = { showAccount = true }) { Text(model.account?.nickname ?: "网易云账号") }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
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
                if (destination == Destination.Search) {
                    OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                        placeholder = { Text(if (qq) "搜索 QQ 音乐歌曲" else "搜索网易云音乐") },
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
                if (destination == Destination.Search) {
                    Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (isQq in listOf(false, true)) {
                            FilterChip(selected = qq == isQq, onClick = {
                                qq = isQq
                                if (search.isNotBlank()) model.search(search, kind, qq)
                            }, label = { Text(if (isQq) "QQ 音乐" else "网易云音乐") })
                        }
                    }
                }
                if (destination == Destination.Search && !qq) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CatalogKind.entries.forEach { category ->
                            FilterChip(
                                selected = kind == category,
                                onClick = {
                                    kind = category
                                    if (search.isNotBlank()) model.search(search, category)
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
                val tracks = when (destination) {
                    Destination.Search -> model.results
                    Destination.Charts -> emptyList()
                    Destination.Favorites -> model.favorites
                    Destination.Local -> if (localPanel == "下载") model.downloaded else model.local
                }
                when {
                    destination == Destination.Search && model.searching ->
                        CenterMessage { CircularProgressIndicator(Modifier.size(32.dp)) }
                    destination == Destination.Search && model.searchError != null -> CenterMessage {
                        Text(model.searchError.orEmpty())
                        TextButton(onClick = { model.search(model.submitted, kind, qq) }) { Text("重试") }
                    }
                    destination == Destination.Charts && model.loadingCharts ->
                        CenterMessage { CircularProgressIndicator(Modifier.size(32.dp)) }
                    destination == Destination.Charts && model.chartError -> CenterMessage {
                        Text("排行榜加载失败")
                        TextButton(onClick = model::loadCharts) { Text("重试") }
                    }
                    destination == Destination.Charts && model.charts.isNotEmpty() -> CatalogList(model.charts, model)
                    destination == Destination.Search && model.entries.isNotEmpty() -> CatalogList(model.entries, model)
                    tracks.isEmpty() -> CenterMessage {
                        Text(when (destination) {
                            Destination.Search -> if (model.submitted.isBlank()) "输入歌曲或歌手名称" else "未找到相关歌曲"
                            Destination.Charts -> "暂无排行榜"
                            Destination.Favorites -> "收藏的歌曲会出现在这里"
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
private fun AccountDialog(model: CodaModel, dismiss: () -> Unit) {
    val profile = model.account
    val qr = model.loginUrl
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(profile?.nickname ?: "登录网易云音乐") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                model.accountStatus?.let { Text(it) }
                if (qr != null) {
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
                    Image(image, contentDescription = "网易云音乐登录二维码", modifier = Modifier.size(210.dp))
                }
                if (profile != null && model.cloudPlaylists.isNotEmpty()) {
                    Text("我的歌单", style = MaterialTheme.typography.titleMedium)
                    LazyColumn(Modifier.heightIn(max = 290.dp)) {
                        itemsIndexed(model.cloudPlaylists, key = { _, entry -> entry.id }) { _, entry ->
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
            if (profile == null) TextButton(onClick = model::startLogin, enabled = !model.loginWorking) {
                Text(if (qr == null) "获取二维码" else "等待扫码")
            } else TextButton(onClick = model::refreshCloudPlaylists) { Text("刷新歌单") }
        },
        dismissButton = {
            if (profile == null) TextButton(onClick = dismiss) { Text("关闭") }
            else TextButton(onClick = { model.signOut(); dismiss() }) { Text("退出登录") }
        },
    )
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
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = model::closeCollection) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            Text(entry.kind.label, style = MaterialTheme.typography.titleMedium)
        }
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
                Button(onClick = { model.play(model.collectionTracks, 0) }) { Text("播放全部") }
                LazyColumn {
                    itemsIndexed(model.collectionTracks, key = { _, track -> track.id }) { index, track ->
                        TrackRow(track, model, { model.play(model.collectionTracks, index) })
                    }
                }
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
private fun TrackRow(track: Track, model: CodaModel, play: () -> Unit, remove: (() -> Unit)? = null) {
    val selected = model.current?.id == track.id
    var actions by remember { mutableStateOf(false) }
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
                DropdownMenuItem(text = { Text("加入待播") }, onClick = {
                    actions = false
                    model.append(track)
                })
                if (track.id.toLongOrNull() != null && model.account != null) {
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
                if (remove != null) DropdownMenuItem(text = { Text("从本地列表移除") }, onClick = {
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
    var panel by rememberSaveable { mutableStateOf("歌词") }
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
            listOf("歌词", "待播").forEach { tab ->
                FilterChip(selected = panel == tab, onClick = { panel = tab }, label = { Text(tab) })
            }
        }
        if (panel == "待播") QueuePanel(model)
        else LyricsPanel(model, track)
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
    val active = Lyrics.activeIndex(model.lyrics, model.position)
    val state = rememberLazyListState()
    LaunchedEffect(active, model.lyrics) {
        if (active >= 0) state.animateScrollToItem((active - 1).coerceAtLeast(0))
    }
    when {
        model.loadingLyrics -> CenterMessage { CircularProgressIndicator(Modifier.size(28.dp)) }
        model.lyricsError != null -> CenterMessage {
            Text(model.lyricsError.orEmpty())
            TextButton(onClick = { model.loadLyrics(track, retry = true) }) { Text("重试") }
        }
        model.lyrics.isEmpty() -> CenterMessage { Text("暂无同步歌词", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else -> LazyColumn(state = state, contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp)) {
            itemsIndexed(model.lyrics) { index, line ->
                Column(Modifier.fillMaxWidth().clickable { model.seek(line.time) }.padding(vertical = 9.dp)) {
                    val muted = MaterialTheme.colorScheme.onSurfaceVariant
                    val highlighted = MaterialTheme.colorScheme.primary
                    if (index == active && line.syllables.isNotEmpty()) {
                        val annotated = buildAnnotatedString {
                            line.syllables.forEach { unit ->
                                withStyle(SpanStyle(color = if (unit.time <= model.position) highlighted else muted)) {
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
                    line.romanization?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    line.translation?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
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
                IconButton(onClick = { model.removeFromQueue(index) }) { Icon(Icons.Default.Close, "移出待播") }
            }
        }
    }
}

private fun timeText(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
