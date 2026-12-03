package org.feoearth.coda

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class PhoneTab(val title: String, val icon: ImageVector) {
    Home("推荐", Icons.Default.Home), Explore("探索", Icons.Default.Search), Library("我的", Icons.Default.AccountCircle)
}

private val neteaseExploreCategories = listOf(
    "全部", "推荐歌单", "精品歌单", "排行榜", "官方", "华语", "流行", "摇滚", "民谣", "电子", "轻音乐",
    "说唱", "爵士", "古典", "影视原声", "ACG", "古风", "怀旧", "治愈", "放松", "伤感", "快乐",
    "学习", "工作", "运动", "驾车", "夜晚",
)

internal enum class PhonePage(val title: String) {
    Charts("排行榜"), Playlists("推荐歌单"), Daily("每日推荐"), Radio("私人漫游"),
    Favorites("我喜欢的音乐"), SavedAlbums("收藏的专辑"), FollowedArtists("关注的歌手"), History("最近播放"), OnlineHistory("云端最近播放"), ListeningRank("听歌排行"),
    Cloud("音乐云盘"),
    Files("本地音乐"), Downloads("下载管理");

    val subscriptionKind: CatalogKind? get() = when (this) {
        SavedAlbums -> CatalogKind.Albums
        FollowedArtists -> CatalogKind.Artists
        else -> null
    }
}

@Composable
internal fun PhonePages(
    model: CodaModel, pageStates: SaveableStateHolder, tab: PhoneTab, page: PhonePage?, query: String, kind: CatalogKind, bottom: Dp,
    searchKeywords: Result<List<SearchKeyword>>?,
    onPage: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit, onBack: () -> Unit, onQuery: (String) -> Unit, onKind: (CatalogKind) -> Unit,
    onSubmit: (String) -> Unit, onProvider: (MusicProvider) -> Unit, onAccount: () -> Unit, onSettings: () -> Unit,
) {
    val provider = model.selectedProvider
    var rankPeriod by rememberSaveable { mutableStateOf(ListeningPeriod.Week) }
    val listeningPeriod = when (page) {
        PhonePage.OnlineHistory -> ListeningPeriod.Recent
        PhonePage.ListeningRank -> rankPeriod
        else -> null
    }
    LaunchedEffect(listeningPeriod, model.subscriptionSessionVersion) {
        if (listeningPeriod != null) model.loadListening(listeningPeriod)
    }
    val subscriptionKind = page?.subscriptionKind?.takeIf { provider == MusicProvider.Netease }
    LaunchedEffect(subscriptionKind, model.subscriptionSessionVersion) {
        if (subscriptionKind != null) model.loadSubscriptions(subscriptionKind)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::importAudio)
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::uploadMusicCloud)
    val context = LocalContext.current
    var pendingDeletion by remember(model.subscriptionSessionVersion, page) { mutableStateOf<CloudSong?>(null) }
    LaunchedEffect(page, model.subscriptionSessionVersion) {
        if (page == PhonePage.Cloud && provider == MusicProvider.Netease) model.loadMusicCloud()
    }
    if (page == PhonePage.Cloud) pendingDeletion?.let { song ->
        AlertDialog(
            onDismissRequest = { pendingDeletion = null },
            title = { Text("从云盘删除歌曲？") },
            text = { Text("「${song.track.title}」将从网易云盘删除。此操作无法撤销。") },
            dismissButton = { TextButton(onClick = { pendingDeletion = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !model.cloudLibraryUpdating, onClick = {
                    pendingDeletion = null
                    model.deleteMusicCloudSong(song)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    val trending = remember(model.charts) {
        model.charts.firstOrNull { it.title.contains("热歌") || it.title.contains("TOP500", ignoreCase = true) }
            ?: model.charts.firstOrNull()
    }
    LaunchedEffect(tab, page, trending) {
        if (tab == PhoneTab.Home && page == null && trending != null) model.loadChartPreview(trending)
    }
    pageStates.SaveableStateProvider("${tab.name}/${page?.name.orEmpty()}/${provider.name}") {
        var exploreCategory by rememberSaveable { mutableStateOf("全部") }
        LaunchedEffect(query.isBlank(), exploreCategory) {
            if (tab == PhoneTab.Explore && page == null && provider == MusicProvider.Netease && query.isBlank() &&
                exploreCategory != "推荐歌单" && exploreCategory != "排行榜") {
                model.loadExplorePlaylists(exploreCategory)
            }
        }
        Column(Modifier.widthIn(max = 700.dp).fillMaxSize()) {
            if (page != null) BackLabel(tab.title, onBack)
            if (page == PhonePage.Downloads) {
                PageTitle(page.title)
                Box(Modifier.fillMaxSize().padding(bottom = bottom)) { DownloadsScreen(model) }
                return@Column
            }
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottom + 16.dp)) {
                item {
                    val title = page?.title ?: if (tab == PhoneTab.Explore && query.isNotBlank()) "搜索：${query.trim()}" else tab.title
                    PageTitle(title, root = page == null) {
                        when {
                            subscriptionKind != null && model.account != null ->
                                IconButton(onClick = { model.loadSubscriptions(subscriptionKind, refresh = true) },
                                    enabled = !model.subscriptionContent(subscriptionKind).loading) {
                                    Icon(Icons.Default.Refresh, "刷新收藏")
                                }
                            listeningPeriod != null && model.account != null ->
                                IconButton(onClick = { model.loadListening(listeningPeriod, refresh = true) },
                                    enabled = !model.listeningContent(listeningPeriod).loading) {
                                    Icon(Icons.Default.Refresh, "刷新播放记录")
                                }
                            page == PhonePage.Cloud && model.account != null -> Row {
                                IconButton(onClick = { model.loadMusicCloud(refresh = true) },
                                    enabled = !model.musicCloud.loading) { Icon(Icons.Default.Refresh, "刷新云盘") }
                                IconButton(onClick = { upload.launch(arrayOf("audio/*")) },
                                    enabled = !model.cloudLibraryUpdating) { Icon(Icons.Default.Add, "上传到云盘") }
                            }
                            page == PhonePage.Files -> IconButton(onClick = { picker.launch(arrayOf("audio/*")) }) {
                                Icon(Icons.Default.Add, "导入音频")
                            }
                            page == PhonePage.History && model.history.isNotEmpty() ->
                                TextButton(onClick = model::clearHistory) { Text("清空") }
                            page == null && tab == PhoneTab.Library -> IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "设置") }
                            else -> Unit
                        }
                    }
                }
                when {
                    subscriptionKind != null -> {
                        val savedItems = model.subscriptionContent(subscriptionKind)
                        if (model.account == null) {
                            item { TextButton(onClick = onAccount) { Text("登录网易云音乐后查看") } }
                        } else {
                            if (savedItems.entries.isNotEmpty() && savedItems.error != null) {
                                item { FeedStatus(false, true, "") { model.loadSubscriptions(subscriptionKind, refresh = true) } }
                            }
                            catalogRows(savedItems.entries, onCollection) {
                                val empty = if (subscriptionKind == CatalogKind.Albums) "暂无收藏的专辑" else "暂无关注的歌手"
                                FeedStatus(savedItems.loading, savedItems.error != null, empty) {
                                    model.loadSubscriptions(subscriptionKind, refresh = true)
                                }
                            }
                        }
                    }
                    listeningPeriod != null -> {
                        if (model.account == null) {
                            item { TextButton(onClick = onAccount) { Text("登录网易云音乐后查看") } }
                        } else {
                            if (page == PhonePage.ListeningRank) item {
                                model.listeningStatistics?.let { stats ->
                                    val items = listOfNotNull(
                                        stats.level?.let { "等级 $it" },
                                        stats.songs?.let { "累计听歌 $it 首" },
                                        stats.follows?.let { "关注 $it" },
                                        stats.followers?.let { "粉丝 $it" },
                                        stats.playlists?.let { "歌单 $it" },
                                    )
                                    if (items.isNotEmpty()) MutedText(items.joinToString(" · "))
                                }
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                                    listOf(ListeningPeriod.Week to "最近一周", ListeningPeriod.Overall to "所有时间")
                                        .forEachIndexed { index, (value, label) ->
                                            SegmentedButton(
                                                shape = SegmentedButtonDefaults.itemShape(index, 2),
                                                selected = value == rankPeriod, onClick = { rankPeriod = value },
                                            ) { Text(label) }
                                        }
                                }
                            }
                            listeningRows(model, listeningPeriod)
                        }
                    }
                    page == PhonePage.Cloud -> {
                        val cloud = model.musicCloud
                        val snapshot = cloud.snapshot
                        when {
                            model.account == null -> item { TextButton(onClick = onAccount) { Text("登录网易云音乐后查看") } }
                            else -> {
                                if (snapshot?.size != null && snapshot.capacity != null) item {
                                    val used = android.text.format.Formatter.formatShortFileSize(context, snapshot.size)
                                    val total = android.text.format.Formatter.formatShortFileSize(context, snapshot.capacity)
                                    MutedText("已用 $used / $total")
                                }
                                if (model.cloudLibraryUpdating) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                val songs = snapshot?.songs.orEmpty()
                                if (cloud.loading || cloud.error || songs.isEmpty()) item {
                                    FeedStatus(cloud.loading, cloud.error, if (songs.isEmpty()) "云盘暂无歌曲" else "") {
                                        model.loadMusicCloud(refresh = true)
                                    }
                                }
                                if (songs.isNotEmpty()) {
                                    val tracks = songs.map(CloudSong::track)
                                    item { TextButton(onClick = { model.play(tracks, 0) }) { Text("播放全部") } }
                                    itemsIndexed(songs, key = { _, song -> song.cloudId }) { index, song ->
                                        TrackRow(song.track, model, play = { model.play(tracks, index) },
                                            remove = if (model.cloudLibraryUpdating) null else ({ pendingDeletion = song }),
                                            removeLabel = "从云盘删除")
                                    }
                                }
                            }
                        }
                    }
                    page == PhonePage.Charts -> catalogRows(model.charts, onCollection) {
                        FeedStatus(model.loadingCharts, model.chartError, "暂无排行榜") { model.loadCharts(provider) }
                    }
                    page == PhonePage.Playlists -> catalogRows(model.discovery.entries, onCollection) {
                        FeedStatus(model.discovery.loading, model.discovery.error != null, "暂无推荐歌单") { model.loadDiscovery("歌单推荐", true) }
                    }
                    page == PhonePage.Daily || page == PhonePage.Radio -> {
                        val tracks = model.discovery.tracks
                        if (tracks.isEmpty()) item {
                            FeedStatus(model.discovery.loading, model.discovery.error != null, "暂无歌曲") {
                                model.loadDiscovery(if (page == PhonePage.Daily) "每日推荐" else "私人 FM", true)
                            }
                        } else {
                            item { TextButton(onClick = { model.play(tracks, 0) }) { Icon(Icons.Default.PlayArrow, null); Text("播放全部") } }
                            trackRows(tracks, model)
                        }
                    }
                    page == PhonePage.Files || page == PhonePage.Favorites || page == PhonePage.History -> {
                        val tracks = when (page) {
                            PhonePage.Files -> model.local
                            PhonePage.History -> model.history
                            else -> model.favorites
                        }
                        if (page == PhonePage.Files) model.libraryError?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                        if (tracks.isEmpty()) item {
                            if (page == PhonePage.Files) TextButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("导入音频") }
                            else MutedText(if (page == PhonePage.History) "暂无播放记录" else "暂无收藏的歌曲")
                        } else trackRows(tracks, model, allowRemoval = page == PhonePage.Files)
                    }
                    tab == PhoneTab.Home -> homeFeed(model, trending, onPage, onCollection, onAccount)
                    tab == PhoneTab.Explore -> {
                        val directSuggestions = provider == MusicProvider.Qishui
                        val hasQuery = query.isNotBlank()
                        item {
                            val hint = if (provider.hasCollections || directSuggestions) "搜索歌曲、歌手、专辑、歌单" else "搜索歌曲"
                            SearchField(query, onQuery, hint, { onSubmit(query) }, Modifier.padding(bottom = 12.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProviderPicker(provider, onProvider)
                                if (!hasQuery) AccentPill("排行榜") { onPage(PhonePage.Charts) }
                            }
                        }
                        val keywords = searchKeywords?.getOrNull().orEmpty()
                        if (keywords.isNotEmpty()) item {
                            val caption = when {
                                hasQuery -> "搜索联想"
                                provider == MusicProvider.Netease -> "推荐搜索"
                                else -> "热门搜索"
                            }
                            Text(caption, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleSmall)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                                itemsIndexed(keywords, key = { _, item -> item.text }) { _, word ->
                                    AssistChip(
                                        onClick = {
                                            val collection = word.collection
                                            val track = word.track
                                            when {
                                                collection != null -> onCollection(collection)
                                                track != null -> {
                                                    onSubmit(query)
                                                    model.play(listOf(track), 0)
                                                }
                                                else -> onSubmit(word.text)
                                            }
                                        },
                                        label = { Text(word.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        modifier = Modifier.widthIn(max = 220.dp),
                                    )
                                }
                            }
                        }
                        if (hasQuery && directSuggestions) item {
                            when {
                                searchKeywords == null -> FeedStatus(true, false, "") {}
                                searchKeywords.isFailure -> MutedText("汽水音乐暂时无法返回搜索联想")
                                keywords.isEmpty() -> MutedText("没有找到相关联想")
                            }
                        } else if (!hasQuery) {
                            if (provider == MusicProvider.Netease) {
                                neteaseExplore(model, exploreCategory, { exploreCategory = it }, onCollection)
                            } else {
                                item { SectionTitle("排行榜") { onPage(PhonePage.Charts) } }
                                catalogRows(model.charts, onCollection) {
                                    FeedStatus(model.loadingCharts, model.chartError, "暂无排行榜") { model.loadCharts(provider) }
                                }
                            }
                        } else {
                            item {
                                if (provider.hasCollections) Row(Modifier.fillMaxWidth().padding(top = 12.dp)
                                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(9.dp)).padding(3.dp)) {
                                    CatalogKind.entries.forEach { category ->
                                        Box(Modifier.weight(1f).clip(RoundedCornerShape(7.dp))
                                            .background(if (category == kind) MaterialTheme.colorScheme.surface else Color.Transparent)
                                            .clickable { onKind(category) }.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                            Text(if (category == CatalogKind.Songs) "单曲" else category.label, fontSize = 13.sp)
                                        }
                                    }
                                }
                                SectionTitle(if (kind == CatalogKind.Songs) "单曲" else kind.label)
                            }
                            when {
                                model.searching || model.submitted != CatalogSearch(query.trim(), kind, provider) -> item { FeedStatus(true, false, "") {} }
                                model.searchError != null -> item { FeedStatus(false, true, "") { model.search(query, kind, provider) } }
                                model.entries.isNotEmpty() -> catalogRows(model.entries, onCollection) {}
                                model.results.isNotEmpty() -> trackRows(model.results, model)
                                else -> item { MutedText("没有找到相关结果") }
                            }
                        }
                    }
                    else -> libraryFeed(model, onPage, onCollection, onAccount, onProvider)
                }
            }
        }
    }
}

private fun LazyListScope.homeFeed(model: CodaModel, trending: CatalogEntry?, open: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit, account: () -> Unit) {
    val netease = model.selectedProvider == MusicProvider.Netease
    val personal = netease && model.account != null
    val provider = model.selectedProvider
    val signedIn = if (netease) personal else model.providerAccounts[provider]?.nickname != null
    if (!signedIn && provider != MusicProvider.Qishui) item {
        Column(Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.AccountCircle, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("登录${provider.label}后查看", Modifier.padding(top = 6.dp), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            MutedText("每日推荐、私人推荐等内容需登录后查看")
            Button(onClick = account, modifier = Modifier.padding(top = 8.dp)) { Text("登录${provider.label}") }
        }
    }
    if (personal) item {
        val radars = model.radarPlaylists
        val columns = maxOf(2, (radars.size + 3) / 2)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tile = (maxWidth - 12.dp) / 2
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(columns) { column ->
                    Column(Modifier.width(tile), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (column) {
                            0 -> FeatureTile("每日推荐", "根据你的口味每天更新", model.dailyCover, Modifier.fillMaxWidth()) { open(PhonePage.Daily) }
                            1 -> FeatureTile("私人漫游", "随机探索", model.favorites.firstOrNull { it.artwork != null }?.artwork,
                                Modifier.fillMaxWidth()) { open(PhonePage.Radio) }
                            else -> radars.getOrNull(column - 2)?.let { entry ->
                                FeatureTile(entry.title, entry.subtitle, entry.artwork, Modifier.fillMaxWidth()) { onCollection(entry) }
                            }
                        }
                        radars.getOrNull(columns - 2 + column)?.let { entry ->
                            FeatureTile(entry.title, entry.subtitle, entry.artwork, Modifier.fillMaxWidth()) { onCollection(entry) }
                        }
                    }
                }
            }
        }
    }
    if (trending != null) {
        item { SectionTitle(trending.title) { onCollection(trending) } }
        if (model.chartPreview.tracks.isNotEmpty()) {
            val tracks = model.chartPreview.tracks
            itemsIndexed(tracks.take(3), key = { _, t -> "preview/${t.id}" }) { i, t -> TrackRow(t, model, { model.play(tracks, i) }) }
        } else item { FeedStatus(model.chartPreview.loading, model.chartPreview.error != null, "暂无歌曲") { model.loadChartPreview(trending) } }
    }
    if (netease) {
        item { SectionTitle("推荐歌单") { open(PhonePage.Playlists) } }
        catalogRows(model.discovery.entries.take(4), onCollection) {
            FeedStatus(model.discovery.loading, model.discovery.error != null, "暂无推荐歌单") { model.loadDiscovery("歌单推荐", true) }
        }
    }
    item { SectionTitle("排行榜") { open(PhonePage.Charts) } }
    catalogRows(model.charts.take(4), onCollection) {
        FeedStatus(model.loadingCharts, model.chartError, "暂无排行榜") { model.loadCharts(provider) }
    }
}

private fun LazyListScope.libraryFeed(model: CodaModel, open: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit, account: () -> Unit,
    selectProvider: (MusicProvider) -> Unit) {
    val provider = model.selectedProvider
    val nickname = if (provider == MusicProvider.Netease) model.account?.nickname else model.providerAccounts[provider]?.nickname
    item {
        Column(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.AccountCircle, null, Modifier.size(112.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .48f))
            Text(nickname ?: "我的", Modifier.padding(top = 10.dp), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            ProviderPicker(provider, selectProvider)
            if (nickname == null) {
                MutedText("同步我喜欢的音乐、歌单与收藏")
                Button(onClick = account, modifier = Modifier.padding(top = 8.dp)) { Text("登录${provider.label}") }
            } else TextButton(onClick = account) { Text("管理账号") }
        }
        SectionTitle("资料库")
    }
    val pages = buildList {
        add(PhonePage.Favorites to Icons.Default.Favorite)
        if (provider == MusicProvider.Netease) {
            add(PhonePage.SavedAlbums to Icons.Default.FavoriteBorder)
            add(PhonePage.FollowedArtists to Icons.Default.Person)
            add(PhonePage.OnlineHistory to Icons.Default.DateRange)
            add(PhonePage.ListeningRank to Icons.AutoMirrored.Filled.List)
            add(PhonePage.Cloud to Icons.Default.KeyboardArrowUp)
        }
        add(PhonePage.History to Icons.AutoMirrored.Filled.List)
        add(PhonePage.Files to Icons.Default.Phone)
        add(PhonePage.Downloads to Icons.Default.KeyboardArrowDown)
    }
    itemsIndexed(pages) { _, (page, icon) ->
        Row(Modifier.fillMaxWidth().clickable { open(page) }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(23.dp), tint = MaterialTheme.colorScheme.primary)
            Text(page.title, Modifier.weight(1f).padding(start = 14.dp), fontSize = 17.sp)
            Chevron()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    val playlists = if (provider == MusicProvider.Netease) model.cloudPlaylists else model.providerAccounts[provider]?.playlists.orEmpty()
    item { SectionTitle("我的歌单", account) }
    catalogRows(playlists, onCollection) {
        TextButton(onClick = account) { Text(if (nickname == null) "登录后查看歌单" else "管理歌单") }
    }
}

private fun LazyListScope.listeningRows(model: CodaModel, period: ListeningPeriod) {
    val state = model.listeningContent(period)
    if (state.loading || state.error || state.entries.isEmpty()) item {
        FeedStatus(state.loading, state.error, if (state.entries.isEmpty()) "暂无播放记录" else "") {
            model.loadListening(period, refresh = true)
        }
    }
    val tracks = state.entries.map(ListeningEntry::track)
    itemsIndexed(state.entries, key = { index, row -> "$index/${row.track.id}/${row.playedAtMillis}" }) { index, row ->
        Column {
            TrackRow(row.track, model, play = { model.play(tracks, index) })
            val detail = when {
                row.count != null -> "播放 ${row.count} 次"
                row.playedAtMillis != null -> android.text.format.DateUtils.formatDateTime(
                    LocalContext.current, row.playedAtMillis,
                    android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME,
                )
                else -> null
            }
            if (detail != null) Text(detail, Modifier.padding(start = 56.dp, bottom = 5.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun LazyListScope.trackRows(tracks: List<Track>, model: CodaModel, allowRemoval: Boolean = false) {
    itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
        TrackRow(track, model, { model.play(tracks, index) }, if (allowRemoval) ({ model.removeLocal(track) }) else null)
    }
}

private fun LazyListScope.neteaseExplore(
    model: CodaModel, category: String, select: (String) -> Unit, open: (CatalogEntry) -> Unit,
) {
    item {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            itemsIndexed(neteaseExploreCategories, key = { _, value -> value }) { _, value ->
                FilterChip(selected = value == category, onClick = { select(value) }, label = { Text(value) })
            }
        }
    }
    when (category) {
        "排行榜" -> catalogRows(model.charts, open) {
            FeedStatus(model.loadingCharts, model.chartError, "暂无排行榜") { model.loadCharts(MusicProvider.Netease) }
        }
        "推荐歌单" -> catalogRows(model.discovery.entries, open) {
            FeedStatus(model.discovery.loading, model.discovery.error != null, "暂无推荐歌单") { model.loadDiscovery("歌单推荐", true) }
        }
        else -> {
            val state = model.explorePlaylistContent(category)
            val loadMore = { model.loadExplorePlaylists(category, more = true) }
            catalogRows(state.entries, open) { FeedStatus(state.loading, state.error, "暂无歌单", loadMore) }
            if (state.entries.isNotEmpty()) item {
                when {
                    state.loading || state.error -> FeedStatus(state.loading, state.error, "", loadMore)
                    state.next != null -> TextButton(onClick = loadMore) { Text("加载更多歌单") }
                }
            }
        }
    }
}

private fun LazyListScope.catalogRows(entries: List<CatalogEntry>, open: (CatalogEntry) -> Unit,
    empty: @Composable () -> Unit) {
    if (entries.isEmpty()) item { empty() }
    else items((entries.size + 1) / 2) { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (column in 0..1) {
                val entry = entries.getOrNull(2 * row + column)
                when {
                    entry == null -> Spacer(Modifier.weight(1f))
                    else -> Column(Modifier.weight(1f).clickable { open(entry) }) {
                        Artwork(entry.displayTrack(), Modifier.fillMaxWidth().aspectRatio(1f), 18.dp)
                        Text(entry.title, Modifier.padding(top = 6.dp), fontSize = 15.sp, lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (entry.subtitle.isNotBlank()) MutedText(entry.subtitle)
                    }
                }
            }
        }
    }
}

@Composable
private fun FeatureTile(title: String, subtitle: String, url: String?, modifier: Modifier, open: () -> Unit) {
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(22.dp)).clickable(onClick = open)) {
        Artwork(Track("", title, "", artwork = url), Modifier.fillMaxSize(), 0.dp)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .08f),
            Color.Black.copy(alpha = .84f)))))
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
            Text(title, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = Color.White)
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = .86f))
        }
    }
}

@Composable
private fun PageTitle(title: String, root: Boolean = true, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = if (root) 32.dp else 6.dp, bottom = 20.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 34.sp, lineHeight = 40.sp,
            fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

@Composable
internal fun SectionTitle(title: String, action: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (action != null) Modifier.clickable(onClick = action) else Modifier)
        .padding(top = 20.dp, bottom = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f, fill = false).semantics { heading() }, fontSize = 22.sp, lineHeight = 28.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (action != null) Chevron()
    }
}

@Composable
private fun Chevron() { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary) }

@Composable
internal fun BackLabel(title: String, onBack: () -> Unit) {
    TextButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回"); Spacer(Modifier.width(4.dp)); Text(title) }
}

@Composable
internal fun MutedText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 19.sp,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun FeedStatus(loading: Boolean, failed: Boolean, empty: String, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            failed -> TextButton(onClick = retry) { Text("加载失败，重试") }
            empty.isNotBlank() -> MutedText(empty)
        }
    }
}

@Composable
private fun AccentPill(label: String, onClick: () -> Unit) {
    Text(label, Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primaryContainer)
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        color = MaterialTheme.colorScheme.onPrimaryContainer, fontSize = 14.sp, fontWeight = FontWeight.Medium)
}

@Composable
private fun ProviderPicker(provider: MusicProvider, select: (MusicProvider) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { menu = true }.padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(provider.label, fontSize = 14.sp)
            Icon(Icons.Default.ArrowDropDown, "切换音乐平台", Modifier.size(18.dp))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            MusicProvider.entries.forEach { item ->
                DropdownMenuItem(text = { Text(item.label) }, trailingIcon = { if (item == provider) Icon(Icons.Default.Check, "已选择") },
                    onClick = { menu = false; select(item) })
            }
        }
    }
}

@Composable
internal fun SearchField(value: String, change: (String) -> Unit, hint: String, submit: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value = value, onValueChange = change, singleLine = true, modifier = modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }), decorationBox = { field ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.surfaceVariant)
                .heightIn(min = 44.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    if (value.isEmpty()) Text(hint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = colors.onSurfaceVariant)
                    field()
                }
                if (value.isNotEmpty()) IconButton(onClick = { change("") }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, "清空搜索", Modifier.size(17.dp))
                }
            }
        })
}
