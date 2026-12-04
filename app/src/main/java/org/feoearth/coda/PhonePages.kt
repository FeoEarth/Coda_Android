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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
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

internal enum class PhonePage(val title: String) {
    Charts("排行榜"), Playlists("推荐歌单"), ExploreCategory("歌单"), Daily("每日推荐"), Radio("私人漫游"),
    Trending("近期热播"), Regional("分地区热门"), NewSongs("新歌速递"), Radios("电台"),
    LikedSuggestions("根据你喜爱的歌曲推荐"), SongSuggestions("根据歌曲为你推荐"),
    CreatedPlaylists("创建的歌单"), SavedPlaylists("收藏的歌单"),
    Favorites("我喜欢的音乐"), LikedSongs("我喜欢的音乐"), Collections("我的收藏"),
    SavedAlbums("收藏的专辑"), FollowedArtists("收藏的歌手"),
    History("本机播放记录"), OnlineHistory("最近播放"), ListeningRank("播放排行"),
    Cloud("音乐云盘"), Files("本地音乐"), Downloads("我的下载");

    fun titleFor(provider: MusicProvider): String = when {
        this == CreatedPlaylists && provider != MusicProvider.Netease -> "我的歌单"
        this == Daily && provider == MusicProvider.QQ -> "每日 30 首"
        else -> title
    }

    internal val recommendation: DiscoveryFeed? get() = when (this) {
        Trending -> DiscoveryFeed.Trending
        Regional -> DiscoveryFeed.Regional
        NewSongs -> DiscoveryFeed.NewSongs
        Radios -> DiscoveryFeed.Radios
        LikedSuggestions -> DiscoveryFeed.LikedSuggestions
        SongSuggestions -> DiscoveryFeed.SongSuggestions
        else -> null
    }

    val subscriptionKind: CatalogKind? get() = when (this) {
        SavedAlbums -> CatalogKind.Albums
        FollowedArtists -> CatalogKind.Artists
        else -> null
    }
}

@Composable
internal fun PhonePages(
    model: CodaModel, pageStates: SaveableStateHolder, destination: PhoneDestination,
    query: String, searchTab: SearchTab, bottom: Dp, wide: Boolean,
    searchKeywords: Result<List<SearchKeyword>>?,
    onPage: (PhonePage) -> Unit, onExploreCategory: (String) -> Unit, onCollection: (CatalogEntry) -> Unit,
    onBack: () -> Unit, onQuery: (String) -> Unit, onSearchTab: (SearchTab) -> Unit,
    onSubmit: (String) -> Unit, onProvider: (MusicProvider) -> Unit, onAccount: () -> Unit, onSettings: () -> Unit,
    onSignOut: () -> Unit, searchFocus: (() -> Unit)? = null,
) {
    val tab = destination.tab
    val page = destination.page
    val provider = model.selectedProvider
    val tabVisible = LocalPhoneTabVisible.current
    val listeningSignedIn = model.profileNickname(provider) != null
    var rankPeriod by rememberSaveable { mutableStateOf(ListeningPeriod.Week) }
    val listeningPeriod = when (page) {
        PhonePage.OnlineHistory -> ListeningPeriod.Recent
        PhonePage.ListeningRank -> rankPeriod
        else -> null
    }
    LaunchedEffect(tabVisible, provider, listeningPeriod, listeningSignedIn, model.subscriptionSessionVersion) {
        if (tabVisible && listeningPeriod != null && listeningSignedIn) model.loadListening(listeningPeriod)
    }
    val subscriptionKind = page?.subscriptionKind?.takeIf { provider == MusicProvider.Netease || provider == MusicProvider.QQ }
    LaunchedEffect(tabVisible, subscriptionKind, model.subscriptionSessionVersion) {
        if (tabVisible && subscriptionKind != null) model.loadSubscriptions(subscriptionKind)
    }
    val picker = if (page == PhonePage.Files) {
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::importAudio)
    } else null
    val upload = if (page == PhonePage.Cloud && provider == MusicProvider.Netease) {
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::uploadMusicCloud)
    } else null
    val context = LocalContext.current
    var pendingDeletion by remember(model.subscriptionSessionVersion, page) { mutableStateOf<CloudSong?>(null) }
    LaunchedEffect(tabVisible, page, provider, model.subscriptionSessionVersion) {
        if (tabVisible && page == PhonePage.Cloud && provider == MusicProvider.Netease) model.loadMusicCloud()
        if (tabVisible && page == PhonePage.Cloud && provider == MusicProvider.QQ) model.loadQQCloud()
    }
    if (tabVisible && page == PhonePage.Cloud) pendingDeletion?.let { song ->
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
    LaunchedEffect(tabVisible, tab, page, trending) {
        if (tabVisible && tab == PhoneTab.Home && page == null && trending != null) model.loadChartPreview(trending)
    }
    val stateKey = "${tab.name}/${page?.name.orEmpty()}/${provider.name}"
    val exploreCategory = destination.exploreCategory
    pageStates.SaveableStateProvider(if (exploreCategory == null) stateKey else "$stateKey/$exploreCategory") {
        if (page == null && tab == PhoneTab.Explore) {
            ExploreRoot(model, query, searchTab, bottom, wide, searchKeywords, onQuery, onSubmit,
                onSearchTab, onCollection, onExploreCategory, searchFocus) { onPage(PhonePage.Charts) }
            return@SaveableStateProvider
        }
        if (page == PhonePage.ExploreCategory && exploreCategory != null) {
            ExploreCategoryPage(model, exploreCategory, bottom, wide, onBack, onCollection)
            return@SaveableStateProvider
        }
        if (wide && page == null && tab == PhoneTab.Home) {
            LazyColumn(Modifier.fillMaxSize().clipToBounds(),
                contentPadding = PaddingValues(top = 16.dp, bottom = bottom + 16.dp)) {
                homeFeed(model, trending, onPage, onCollection, onAccount, wide = true)
            }
            return@SaveableStateProvider
        }
        if (wide && (page == PhonePage.Charts || page == PhonePage.Playlists)) {
            val playlists = page == PhonePage.Playlists
            val discovery = if (playlists) model.discoveryContent(DiscoveryFeed.Playlists) else null
            TabletCatalogPage(tab.title, page.title, discovery?.entries ?: model.charts, bottom, onBack, onCollection) {
                if (discovery != null) {
                    FeedStatus(discovery.loading, discovery.error != null,
                        if (discovery.entries.isEmpty()) "暂无推荐歌单" else "") {
                        model.loadDiscovery(DiscoveryFeed.Playlists, force = true)
                    }
                } else {
                    FeedStatus(model.loadingCharts, model.chartError, if (model.charts.isEmpty()) "暂无排行榜" else "") {
                        model.loadCharts(provider)
                    }
                }
            }
            return@SaveableStateProvider
        }
        if (tab == PhoneTab.Library && page == null) {
            LibraryProfile(model, bottom, onPage, onCollection, onAccount, onSettings, onSignOut, wide = wide)
            return@SaveableStateProvider
        }
        if (page == PhonePage.Collections) {
            LibraryCollections(model, bottom, wide, showBack = !wide || !destination.isSidebarRoot, onBack, onCollection, onAccount)
            return@SaveableStateProvider
        }
        if (page == PhonePage.LikedSongs) {
            Column(Modifier.fillMaxSize().padding(bottom = bottom)) {
                if (!wide || !destination.isSidebarRoot) CatalogBackBar("账户", page.title, onBack)
                CenterMessage {
                    if (!listeningSignedIn) {
                        Text("登录后查看你喜欢的音乐")
                        TextButton(onClick = onAccount) { Text("登录") }
                    } else {
                        Text(model.accountStatus ?: "暂无喜欢的歌单")
                        TextButton(onClick = model::refreshCloudPlaylists) { Text("刷新") }
                    }
                }
            }
            return@SaveableStateProvider
        }
        if (page != null && (page == PhonePage.CreatedPlaylists || page == PhonePage.SavedPlaylists ||
                !wide && subscriptionKind != null)) {
            LibrarySectionPage(model, page, subscriptionKind, bottom, wide, onBack, onCollection)
            return@SaveableStateProvider
        }
        if (!wide && page == PhonePage.OnlineHistory) {
            LibraryRecents(model, listeningSignedIn, bottom, onAccount, onBack)
            return@SaveableStateProvider
        }
        Column(Modifier.widthIn(max = 700.dp).fillMaxSize()) {
            if (page != null && (!wide || !destination.isSidebarRoot)) BackLabel(tab.title, onBack)
            if (page == PhonePage.Downloads) {
                PageTitle(page.title)
                Box(Modifier.fillMaxSize().padding(bottom = bottom)) { DownloadsScreen(model) }
                return@Column
            }
            LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottom + 16.dp)) {
                item {
                    val title = page?.title ?: tab.title
                    PageTitle(title, root = page == null) {
                        when {
                            subscriptionKind != null && model.account != null ->
                                IconButton(onClick = { model.loadSubscriptions(subscriptionKind, refresh = true) },
                                    enabled = !model.subscriptionContent(subscriptionKind).loading) {
                                    Icon(Icons.Default.Refresh, "刷新收藏")
                                }
                            listeningPeriod != null && listeningSignedIn ->
                                IconButton(onClick = { model.loadListening(listeningPeriod, refresh = true) },
                                    enabled = !model.listeningContent(listeningPeriod).loading) {
                                    Icon(Icons.Default.Refresh, "刷新播放记录")
                                }
                            upload != null && model.account != null -> Row {
                                IconButton(onClick = { model.loadMusicCloud(refresh = true) },
                                    enabled = !model.musicCloud.loading) { Icon(Icons.Default.Refresh, "刷新云盘") }
                                IconButton(onClick = { upload.launch(arrayOf("audio/*")) },
                                    enabled = !model.cloudLibraryUpdating) { Icon(Icons.Default.Add, "上传到云盘") }
                            }
                            picker != null -> IconButton(onClick = { picker.launch(arrayOf("audio/*")) }) {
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
                        if (!listeningSignedIn) {
                            item { TextButton(onClick = onAccount) { Text("登录${provider.label}后查看") } }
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
                    page == PhonePage.Cloud && provider == MusicProvider.QQ -> {
                        val cloud = model.qqCloud
                        val tracks = cloud.files.mapNotNull(QQCloudFile::track)
                        if (model.profileNickname(provider) == null) item {
                            TextButton(onClick = onAccount) { Text("登录 QQ 音乐后查看") }
                        } else {
                            if (cloud.loading || cloud.error || cloud.files.isEmpty()) item {
                                FeedStatus(cloud.loading, cloud.error, "云盘暂无歌曲") { model.loadQQCloud(refresh = true) }
                            }
                            if (tracks.isNotEmpty()) item {
                                TextButton(onClick = { model.play(tracks, 0) }) { Text("播放全部") }
                            }
                            items(cloud.files, key = QQCloudFile::id) { file ->
                                val track = file.track
                                if (track == null) MutedText("${file.name} · 未匹配")
                                else TrackRow(track, model, play = { model.play(tracks, tracks.indexOf(track)) })
                            }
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
                    page == PhonePage.Playlists -> {
                        val discovery = model.discoveryContent(DiscoveryFeed.Playlists)
                        catalogRows(discovery.entries, onCollection) {
                            FeedStatus(discovery.loading, discovery.error != null, "暂无推荐歌单") {
                                model.loadDiscovery(DiscoveryFeed.Playlists, force = true)
                            }
                        }
                    }
                    page == PhonePage.Daily || page == PhonePage.Radio || page?.recommendation != null -> {
                        val feed = page?.recommendation ?: if (page == PhonePage.Daily) DiscoveryFeed.Daily else DiscoveryFeed.Radio
                        val discovery = model.discoveryContent(feed)
                        val tracks = discovery.tracks
                        if (page == PhonePage.Regional) item { NeteaseRegionPicker(model) }
                        if (feed == DiscoveryFeed.SongSuggestions) discovery.seed?.let { seed ->
                            item { MutedText("根据「${seed.title}」为你推荐") }
                        }
                        if (feed == DiscoveryFeed.LikedSuggestions && !listeningSignedIn) item {
                            TextButton(onClick = onAccount) { Text("登录后发现你喜欢的音乐") }
                        }
                        if (discovery.entries.isNotEmpty()) catalogRows(discovery.entries, onCollection) {}
                        if (tracks.isEmpty() && discovery.entries.isEmpty() || discovery.error != null) item {
                            val empty = when (feed) {
                                DiscoveryFeed.LikedSuggestions -> if (listeningSignedIn) "收藏一些喜欢的歌曲，发现更多相似音乐" else ""
                                DiscoveryFeed.SongSuggestions -> "播放一首歌曲，发现更多相似音乐"
                                else -> "暂无歌曲"
                            }
                            FeedStatus(discovery.loading, discovery.error != null, empty) {
                                model.loadDiscovery(feed, force = true)
                            }
                        }
                        if (tracks.isNotEmpty()) {
                            val playTrack: (Int) -> Unit = { index ->
                                if (page == PhonePage.Radio) model.playRadio(tracks, index) else model.play(tracks, index)
                            }
                            item { TextButton(onClick = { playTrack(0) }) { Icon(Icons.Default.PlayArrow, null); Text("播放全部") } }
                            itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                                TrackRow(track, model, { playTrack(index) },
                                    remove = if (page == PhonePage.Daily && provider == MusicProvider.Netease) {
                                        { model.dislikeDaily(track) }
                                    } else null, removeLabel = "不感兴趣")
                            }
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
                            if (picker != null) TextButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("导入音频") }
                            else MutedText(if (page == PhonePage.History) "暂无播放记录" else "暂无收藏的歌曲")
                        } else trackRows(tracks, model, allowRemoval = page == PhonePage.Files)
                    }
                    tab == PhoneTab.Home -> homeFeed(model, trending, onPage, onCollection, onAccount)
                    else -> libraryFeed(model, onPage, onCollection, onAccount, onProvider)
                }
            }
        }
    }
}

@Composable
private fun TabletCatalogPage(
    origin: String, title: String, entries: List<CatalogEntry>, bottom: Dp,
    back: () -> Unit, open: (CatalogEntry) -> Unit, footer: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        CatalogBackBar(origin, title, back)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val width = maxWidth
            LazyColumn(Modifier.fillMaxSize().clipToBounds(), contentPadding = PaddingValues(top = 8.dp, bottom = bottom + 16.dp)) {
                catalogGrid(entries, width, catalogInset(true), open)
                item(key = "catalog status") { footer() }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryRecents(model: CodaModel, signedIn: Boolean, bottom: Dp, onAccount: () -> Unit, back: () -> Unit) {
    val state = model.listeningContent(ListeningPeriod.Recent)
    val tracks = remember(state.entries) { state.entries.map(ListeningEntry::track) }
    val refresh = { model.loadListening(ListeningPeriod.Recent, refresh = true) }
    Column(Modifier.fillMaxSize()) {
        CatalogBackBar("我的", PhonePage.OnlineHistory.title, back)
        if (!signedIn) {
            Box(Modifier.fillMaxWidth().heightIn(min = 300.dp), contentAlignment = Alignment.Center) {
                TextButton(onClick = onAccount) { Text("登录${model.selectedProvider.label}后查看") }
            }
        } else PullToRefreshBox(
            isRefreshing = state.loading && tracks.isNotEmpty(), onRefresh = refresh, modifier = Modifier.weight(1f),
        ) {
            LazyColumn(contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
                if (!(state.loading && tracks.isEmpty())) item(key = "recent controls") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = catalogInset(false)).padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.End) {
                        Row(Modifier.heightIn(min = 44.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Color(0xFFF85B5B), Color(0xFFC92929))),
                                alpha = if (tracks.isEmpty()) .35f else 1f)
                            .clickable(enabled = tracks.isNotEmpty(), role = Role.Button) { model.play(tracks, 0) }
                            .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(PlayerIcons.Play, null, Modifier.size(16.dp), tint = Color.White)
                            Text("播放全部", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (tracks.isEmpty() || state.error) item(key = "recent state") {
                    Box(Modifier.fillMaxWidth().heightIn(min = if (tracks.isEmpty()) 300.dp else 0.dp),
                        contentAlignment = Alignment.Center) {
                        FeedStatus(state.loading, state.error, "暂无播放记录", refresh)
                    }
                }
                itemsIndexed(tracks, key = { index, track -> "$index/${track.id}" }) { index, track ->
                    Column(Modifier.padding(horizontal = catalogInset(false) - 12.dp)) {
                        TrackRow(track, model, play = { model.play(tracks, index) }, libraryStyle = true)
                        if (index + 1 < tracks.size) CatalogTrackDivider()
                    }
                }
            }
        }
    }
}

private fun LazyListScope.homeFeed(
    model: CodaModel, trending: CatalogEntry?, open: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit,
    account: () -> Unit, wide: Boolean = false,
) {
    val netease = model.selectedProvider == MusicProvider.Netease
    val personal = netease && model.account != null || model.selectedProvider == MusicProvider.QQ &&
        model.profileNickname(MusicProvider.QQ) != null
    val provider = model.selectedProvider
    val signedIn = if (netease) personal else model.providerAccounts[provider]?.nickname != null
    val inset = if (wide) catalogInset(true) else 0.dp
    if (!signedIn && provider != MusicProvider.Qishui) item {
        Column(Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(start = inset, end = inset, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.AccountCircle, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("登录${provider.label}后查看", Modifier.padding(top = 6.dp), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            MutedText("每日推荐、私人推荐等内容需登录后查看")
            Button(onClick = account, modifier = Modifier.padding(top = 8.dp)) { Text("登录${provider.label}") }
        }
    }
    if (personal && netease) item {
        val radars = model.radarPlaylists
        val columns = maxOf(2, (radars.size + 3) / 2)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tile = if (wide) CatalogCoverSize else (maxWidth - 12.dp) / 2
            LazyRow(contentPadding = PaddingValues(horizontal = inset),
                horizontalArrangement = Arrangement.spacedBy(if (wide) 16.dp else 12.dp)) {
                items(columns) { column ->
                    Column(Modifier.width(tile), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (column) {
                            0 -> FeatureTile(PhonePage.Daily.titleFor(provider), "根据你的口味每天更新", model.dailyCover,
                                Modifier.fillMaxWidth()) { open(PhonePage.Daily) }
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
    if (personal && provider == MusicProvider.QQ) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("每日 30 首") { open(PhonePage.Daily) } }
                TextButton(onClick = { model.startRadio(provider, guess = true) }) { Text("猜你喜欢") }
                TextButton(onClick = { model.startRadio(provider) }) { Text("私人漫游") }
            }
        }
        val daily = model.discoveryContent(DiscoveryFeed.Daily)
        item {
            if (daily.tracks.isEmpty()) FeedStatus(daily.loading, daily.error != null, "暂无歌曲") {
                model.loadDiscovery(DiscoveryFeed.Daily, force = true)
            } else CatalogTrackShelf(daily.tracks, model, wide, rowsPerColumn = 3)
        }
    }
    if (trending != null && !netease && provider != MusicProvider.QQ) {
        homeSectionTitle(trending.title, inset) { onCollection(trending) }
        if (model.chartPreview.tracks.isNotEmpty()) {
            val tracks = model.chartPreview.tracks
            if (wide) {
                item { CatalogTrackShelf(tracks, model, wide = true, rowsPerColumn = 3, fixedColumnWidth = 357.dp) }
            } else {
                itemsIndexed(tracks.take(3), key = { _, t -> "preview/${t.id}" }) { i, t ->
                    TrackRow(t, model, { model.play(tracks, i) }, rank = model.chartPreview.ranks[t.id])
                }
            }
        } else item { FeedStatus(model.chartPreview.loading, model.chartPreview.error != null, "暂无歌曲") { model.loadChartPreview(trending) } }
    }
    if (netease || provider == MusicProvider.QQ) {
        homeSectionTitle("推荐歌单", inset) { open(PhonePage.Playlists) }
        val discovery = model.discoveryContent(DiscoveryFeed.Playlists)
        val status: @Composable () -> Unit = {
            FeedStatus(discovery.loading, discovery.error != null, "暂无推荐歌单") {
                model.loadDiscovery(DiscoveryFeed.Playlists, force = true)
            }
        }
        if (wide) homeCoverShelf(discovery.entries, inset, onCollection, status)
        else catalogRows(discovery.entries.take(4), onCollection, status)
        homeDiscoveryShelf(model, DiscoveryFeed.Trending, PhonePage.Trending, inset, wide, open, onCollection)
        if (netease) {
            item { NeteaseRegionPicker(model) }
            homeDiscoveryShelf(model, DiscoveryFeed.Regional, PhonePage.Regional, inset, wide, open, onCollection)
            homeDiscoveryShelf(model, DiscoveryFeed.LikedSuggestions, PhonePage.LikedSuggestions, inset, wide, open, onCollection)
            homeDiscoveryShelf(model, DiscoveryFeed.SongSuggestions, PhonePage.SongSuggestions, inset, wide, open, onCollection)
        } else {
            homeDiscoveryShelf(model, DiscoveryFeed.NewSongs, PhonePage.NewSongs, inset, wide, open, onCollection)
            if (signedIn) homeDiscoveryShelf(model, DiscoveryFeed.Radios, PhonePage.Radios, inset, wide, open, onCollection)
        }
    }
    homeSectionTitle("排行榜", inset) { open(PhonePage.Charts) }
    val chartStatus: @Composable () -> Unit = {
        FeedStatus(model.loadingCharts, model.chartError, "暂无排行榜") { model.loadCharts(provider) }
    }
    if (wide) homeCoverShelf(model.charts, inset, onCollection, chartStatus)
    else catalogRows(model.charts.take(4), onCollection, chartStatus)
}

private fun LazyListScope.homeDiscoveryShelf(
    model: CodaModel, feed: DiscoveryFeed, page: PhonePage, inset: Dp, wide: Boolean,
    open: (PhonePage) -> Unit, onCollection: (CatalogEntry) -> Unit,
) {
    val state = model.discoveryContent(feed)
    homeSectionTitle(state.seed?.let { "根据「${it.title}」为你推荐" } ?: feed.title, inset) { open(page) }
    val empty: @Composable () -> Unit = {
        if (feed == DiscoveryFeed.LikedSuggestions && model.account == null) {
            TextButton(onClick = { open(page) }) { Text("登录后发现你喜欢的音乐") }
        } else {
            val message = when (feed) {
                DiscoveryFeed.LikedSuggestions -> "收藏一些喜欢的歌曲，发现更多相似音乐"
                DiscoveryFeed.SongSuggestions -> "播放一首歌曲，发现更多相似音乐"
                else -> "暂无内容"
            }
            FeedStatus(state.loading, state.error != null, message) { model.loadDiscovery(feed, force = true) }
        }
    }
    when {
        state.tracks.isNotEmpty() -> item(key = "feed:${feed.name}") {
            CatalogTrackShelf(state.tracks, model, wide, rowsPerColumn = 3)
        }
        state.entries.isNotEmpty() -> homeCoverShelf(state.entries, inset, onCollection, empty)
        else -> item { empty() }
    }
}

@Composable
private fun NeteaseRegionPicker(model: CodaModel) {
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
        items(NeteaseHomeRegion.entries) { region ->
            TextButton(onClick = { model.selectNeteaseRegion(region) }, enabled = model.neteaseHomeRegion != region) {
                Text(region.label, color = if (model.neteaseHomeRegion == region) MaterialTheme.colorScheme.primary else
                    MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun LazyListScope.homeSectionTitle(title: String, inset: Dp, open: () -> Unit) {
    item { Box(Modifier.padding(horizontal = inset)) { SectionTitle(title, open) } }
}

private fun LazyListScope.homeCoverShelf(
    entries: List<CatalogEntry>, inset: Dp, open: (CatalogEntry) -> Unit, empty: @Composable () -> Unit,
) {
    item {
        if (entries.isEmpty()) {
            empty()
        } else {
            LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items((entries.size + 1) / 2) { column ->
                    Column(Modifier.width(CatalogCoverSize), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        for (index in (column * 2) until minOf(column * 2 + 2, entries.size)) {
                            val entry = entries[index]
                            CatalogCoverCard(entry, Modifier.fillMaxWidth(), open, subtitle = entry.subtitle,
                                reserveTitleSpace = true)
                        }
                    }
                }
            }
        }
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
internal fun PageTitle(title: String, root: Boolean = true, trailing: @Composable () -> Unit = {}) {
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
internal fun FeedStatus(loading: Boolean, failed: Boolean, empty: String, retry: () -> Unit) {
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
private fun ProviderPicker(provider: MusicProvider, select: (MusicProvider) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { menu = true }.padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(provider.label, fontSize = 14.sp)
            Icon(Icons.Default.ArrowDropDown, "切换音乐平台", Modifier.size(18.dp))
        }
        CodaMenu(menu, { menu = false }, "切换音乐平台", anchorVisible = LocalPhoneTabVisible.current,
            alignment = Alignment.Start, width = 194.dp) {
            Column(Modifier.selectableGroup()) {
                MusicProvider.entries.forEach { item ->
                    CodaMenuItem(item.label, selected = item == provider) {
                        menu = false
                        select(item)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchField(
    value: String, change: (String) -> Unit, hint: String, submit: () -> Unit,
    modifier: Modifier = Modifier, height: Dp = 44.dp, capsule: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val shape = if (capsule) CircleShape else RoundedCornerShape(12.dp)
    BasicTextField(value = value, onValueChange = change, singleLine = true, modifier = modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit() }), decorationBox = { field ->
            Row(Modifier.fillMaxWidth().clip(shape)
                .background(if (capsule) colors.surface.copy(alpha = .36f) else colors.onSurface.copy(alpha = .06f))
                .heightIn(min = height).padding(start = 16.dp, end = if (value.isEmpty()) 16.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                Box(Modifier.weight(1f).padding(start = 8.dp)) {
                    if (value.isEmpty()) Text(hint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = colors.onSurfaceVariant.copy(alpha = .68f))
                    field()
                }
                if (value.isNotEmpty()) IconButton(onClick = { change("") }, modifier = Modifier.size(40.dp)) {
                    Box(Modifier.size(17.dp).clip(CircleShape).background(colors.onSurfaceVariant.copy(alpha = .72f)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Close, "清空搜索", Modifier.size(12.dp), tint = colors.surface)
                    }
                }
            }
        })
}
