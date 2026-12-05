package org.feoearth.coda

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class SearchTab(val title: String, val kind: CatalogKind? = null) {
    All("综合"), Songs("单曲", CatalogKind.Songs), Artists("歌手", CatalogKind.Artists),
    Albums("专辑", CatalogKind.Albums), Playlists("歌单", CatalogKind.Playlists),
}

// ExploreShelves.swift shows categories in this order and leaves charts on Home.
private val neteaseExploreCategories = listOf(
    "全部", "推荐歌单", "精品歌单", "官方", "华语", "流行", "摇滚", "民谣", "电子", "轻音乐",
    "说唱", "爵士", "古典", "影视原声", "ACG", "古风", "怀旧", "治愈", "放松", "伤感", "快乐",
    "学习", "工作", "运动", "驾车", "夜晚",
)

@Composable
internal fun ExploreRoot(
    model: CodaModel, query: String, searchTab: SearchTab, bottom: Dp, wide: Boolean,
    searchKeywords: Result<List<SearchKeyword>>?, onQuery: (String) -> Unit, onSubmit: (String) -> Unit,
    selectTab: (SearchTab) -> Unit, open: (CatalogEntry) -> Unit,
    openCategory: (String) -> Unit, searchFocus: (() -> Unit)? = null, openCharts: () -> Unit,
) {
    val provider = model.pageProvider
    val searchScope = model.catalogSearch.provider
    val sourceOrder = model.musicAccounts.directory.order
    val keyword = query.trim()
    val inset = catalogInset(wide)
    val scroll = rememberLazyListState()
    val searchRequester = remember { FocusRequester() }
    val focusRequested = searchFocus != null
    LaunchedEffect(keyword, searchScope, searchTab) { scroll.scrollToItem(0) }
    LaunchedEffect(focusRequested) {
        if (focusRequested) scroll.scrollToItem(0)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
            item(key = "search") {
                Column(Modifier.padding(horizontal = inset)) {
                    if (!wide) PageTitle(if (keyword.isEmpty()) "探索" else "搜索：$keyword")
                    SearchField(query, onQuery, "搜索歌曲、歌手、专辑、歌单", { onSubmit(query) },
                        Modifier.padding(top = if (wide) 8.dp else 0.dp).focusRequester(searchRequester), height = 48.dp)
                }
                LaunchedEffect(focusRequested) {
                    if (searchFocus != null) {
                        searchRequester.requestFocus()
                        searchFocus()
                    }
                }
            }
            val keywords = searchKeywords?.getOrNull().orEmpty().filter {
                it.text != keyword
            }.distinctBy(SearchKeyword::text).take(8)
            if (keywords.isNotEmpty()) item(key = "keywords") {
                LazyRow(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    contentPadding = PaddingValues(horizontal = inset),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(keywords, key = SearchKeyword::text) { suggestion ->
                        val colors = MaterialTheme.colorScheme
                        TextButton(
                            onClick = {
                                val collection = suggestion.collection
                                val track = suggestion.track
                                when {
                                    collection != null -> open(collection)
                                    track != null -> { onSubmit(query); model.play(listOf(track), 0) }
                                    else -> onSubmit(suggestion.text)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                                containerColor = colors.primary.copy(alpha = .16f), contentColor = colors.primary,
                            ),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(suggestion.text, Modifier.widthIn(min = 34.dp, max = 228.dp), fontSize = 16.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            when {
                keyword.isEmpty() && provider == MusicProvider.Netease -> {
                    item(key = "catalog sections") {
                        CatalogExploreLinks(inset, openCategory)
                    }
                    items(neteaseExploreCategories, key = { "category:$it" }) { category ->
                        ExploreShelf(model, category, inset, { openCategory(category) }, open)
                    }
                }
                keyword.isEmpty() && provider == MusicProvider.QQ -> {
                    item(key = "qq catalog sections") { CatalogExploreLinks(inset, openCategory) }
                    item(key = "qq recommendations") {
                        ExploreShelf(model, "推荐歌单", inset, { openCategory("推荐歌单") }, open)
                    }
                    items(model.qqPlaylistCategories, key = QQPlaylistCategory::id) { category ->
                        val route = "${category.id}/${category.title}"
                        ExploreShelf(model, route, inset, { openCategory(route) }, open)
                    }
                    if (model.qqPlaylistCategories.isEmpty()) item {
                        TextButton(onClick = model::loadQQCategories, modifier = Modifier.padding(horizontal = inset)) {
                            Text("重新加载歌单分类")
                        }
                    }
                }
                keyword.isEmpty() -> {
                    item { CatalogSectionHeader("排行榜", Modifier.padding(start = inset, top = 12.dp), openCharts) }
                    if (model.charts.isEmpty()) item {
                        FeedStatus(model.loadingCharts, model.chartError, "暂无排行榜") { model.loadCharts(provider) }
                    } else catalogGrid(model.charts, width, inset, open)
                }
                else -> {
                    item(key = "search scope") {
                        SearchScopePicker(sourceOrder, searchScope, Modifier.padding(horizontal = inset).padding(top = 16.dp)) {
                            model.catalogSearch.select(it)
                        }
                    }
                    val tabs = SearchTab.entries
                    val selected = searchTab.takeIf { it in tabs } ?: SearchTab.Songs
                    if (tabs.size > 1) item(key = "search tabs") {
                        SearchTabPicker(tabs, selected, selectTab, Modifier.padding(horizontal = inset).padding(top = 20.dp))
                    }
                    searchResults(model, keyword, searchScope, selected, width, wide, open, selectTab)
                }
            }
        }
    }
}

@Composable
private fun CatalogExploreLinks(inset: Dp, open: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = { open("新碟") }) { Text("新碟") }
        TextButton(onClick = { open("热门歌手") }) { Text("热门歌手") }
    }
}

@Composable
private fun SearchTabPicker(
    tabs: List<SearchTab>, selected: SearchTab, select: (SearchTab) -> Unit, modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth().clip(shape).background(colors.onSurface.copy(alpha = .08f))
        .padding(2.dp).selectableGroup()) {
        val itemWidth = maxWidth / tabs.size
        val offset by animateDpAsState(itemWidth * tabs.indexOf(selected), label = "Search tab selection")
        Box(Modifier.offset(x = offset).width(itemWidth).height(30.dp).clip(RoundedCornerShape(6.dp))
            .background(colors.surface))
        Row(Modifier.fillMaxWidth()) {
            tabs.forEach { tab ->
                Box(Modifier.weight(1f).heightIn(min = 30.dp)
                    .selectable(tab == selected, role = Role.Tab, onClick = { select(tab) }), contentAlignment = Alignment.Center) {
                    Text(tab.title, fontSize = 13.sp, fontWeight = if (tab == selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun LazyListScope.searchResults(
    model: CodaModel, keyword: String, provider: MusicProvider?, tab: SearchTab, width: Dp, wide: Boolean,
    open: (CatalogEntry) -> Unit, select: (SearchTab) -> Unit,
) {
    val sections = if (tab == SearchTab.All) SearchTab.entries.drop(1) else listOf(tab)
    val results = sections.associateWith { model.catalogSearch.result(keyword, requireNotNull(it.kind)) }
    val inset = catalogInset(wide)
    results.forEach { (section, result) ->
        val tracks = result.data?.tracks.orEmpty()
        val entries = result.data?.entries.orEmpty()
        if (tracks.isNotEmpty() || entries.isNotEmpty()) {
            if (tab == SearchTab.All) {
                item(key = "heading:${section.name}") {
                    CatalogSectionHeader(section.title, Modifier.padding(start = inset, top = 16.dp)) { select(section) }
                }
                if (tracks.isNotEmpty()) item(key = "tracks") {
                    CatalogTrackShelf(tracks, model, wide, rowsPerColumn = 5, searchVersions = result.songVersions,
                        showDividers = false, aggregateSearch = provider == null, footer = if (result.data?.nextOffset != null) ({
                            SearchContinuation(model, keyword, provider, CatalogKind.Songs, result)
                        }) else null)
                }
                else item(key = "shelf:${section.name}") {
                    LazyRow(contentPadding = PaddingValues(horizontal = inset),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(entries, key = CatalogEntry::searchKey) { entry ->
                            val cardWidth = if (entry.kind == CatalogKind.Artists) 128.dp else CatalogCoverSize
                            SearchCollectionCard(entry, Modifier.width(cardWidth), model.catalogSearch, result, provider == null, open)
                        }
                        if (result.data?.nextOffset != null) item(key = "next") {
                            SearchContinuation(model, keyword, provider, requireNotNull(section.kind), result)
                        }
                    }
                }
            } else {
                if (tracks.isNotEmpty()) catalogTrackList(tracks, model, width, wide, searchVersions = result.songVersions,
                    aggregateSearch = provider == null)
                else catalogGrid(entries, width, inset, open, card = { entry, modifier ->
                    SearchCollectionCard(entry, modifier, model.catalogSearch, result, provider == null, open)
                })
                if (result.data?.nextOffset != null) item(key = "next:${section.name}") {
                    SearchContinuation(model, keyword, provider, requireNotNull(section.kind), result)
                }
            }
        }
    }
    val failures = results.filterValues { it.failed.isNotEmpty() }
    if (failures.values.any { MusicProvider.Qishui in it.failed }) item(key = "qishui search permission") {
        val permission by ThirdPartyServices.policy.collectAsState()
        var viewing by remember { mutableStateOf(false) }
        if (permission.search != SignerPermission.Allowed) {
            TextButton(onClick = { viewing = true }, modifier = Modifier.padding(horizontal = inset)) {
                Text("汽水搜索 · 查看服务详情与风险说明")
            }
        }
        if (viewing) SignerPermissionDialog(SignerPurpose.Search, onAllowed = {
            failures.keys.forEach { model.catalogSearch.more(keyword, requireNotNull(it.kind), retry = true) }
        }, onDismiss = { viewing = false })
    }
    if (failures.isNotEmpty() && failures.values.any { it.data != null }) item(key = "search failures") {
        val labels = failures.values.flatMap { it.failed }.distinct().joinToString("、") { it.label }
        TextButton(
            onClick = { failures.keys.forEach { model.catalogSearch.more(keyword, requireNotNull(it.kind), retry = true) } },
            modifier = Modifier.padding(horizontal = inset),
        ) { Text("$labels 搜索失败，重试") }
    }
    val songsLoading = results[SearchTab.Songs]?.loading == true
    if (songsLoading) item(key = "search-song-skeleton") {
        if (tab == SearchTab.All) CatalogSectionHeader("单曲", Modifier.padding(start = inset, top = 16.dp)) {
            select(SearchTab.Songs)
        }
        SearchSongSkeleton(width, wide, if (tab == SearchTab.All) 5 else 7)
    }
    val loading = results.any { (section, value) -> section != SearchTab.Songs && value.loading }
    val error = results.values.any { it.data == null && it.error != null }
    val empty = results.values.none { !it.data?.tracks.isNullOrEmpty() || !it.data?.entries.isNullOrEmpty() }
    if (loading || error || empty && !songsLoading) item {
        FeedStatus(loading, error, "没有找到相关结果") { model.catalogSearch.search(keyword, tab.kind) }
    }
}

@Composable
private fun SearchContinuation(model: CodaModel, query: String, provider: MusicProvider?, kind: CatalogKind, result: CatalogSearchResult) {
    if (result.error == null) LaunchedEffect(query, provider, kind, result.data?.nextOffset) {
        model.catalogSearch.more(query, kind)
    }
    FeedStatus(result.loadingMore || result.error == null, result.error != null, "") {
        model.catalogSearch.more(query, kind)
    }
}

@Composable
private fun ExploreShelf(
    model: CodaModel, category: String, inset: Dp, openCategory: () -> Unit, open: (CatalogEntry) -> Unit,
) {
    val state = exploreCategoryState(model, category)
    val tabVisible = LocalPhoneTabVisible.current
    LaunchedEffect(category, tabVisible, model.subscriptionSessionVersion) {
        if (tabVisible && category != "推荐歌单") model.loadExplorePlaylists(category)
    }
    val more = { loadExploreCategory(model, category) }
    Column(Modifier.fillMaxWidth().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        CatalogSectionHeader(category.substringAfter('/'), Modifier.padding(start = inset), openCategory)
        if (state.entries.isEmpty() && state.error) {
            FeedStatus(false, true, "", more)
        } else if (state.entries.isEmpty() && !state.loading) {
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { MutedText("暂无歌单") }
        } else {
            LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val columns = if (state.entries.isEmpty()) 2 else (state.entries.size + 1) / 2
                items(columns) { column ->
                    Column(Modifier.width(CatalogCoverSize), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        repeat(2) { row ->
                            val entry = state.entries.getOrNull(column * 2 + row)
                            if (entry != null) CatalogCoverCard(entry, Modifier.fillMaxWidth(), open, reserveTitleSpace = true)
                            else if (state.entries.isEmpty()) {
                                Spacer(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(CatalogCoverRadius))
                                    .background(MaterialTheme.colorScheme.surfaceVariant))
                                Spacer(Modifier.height(28.dp))
                            }
                        }
                    }
                }
                if (state.entries.isNotEmpty() && (state.loading || state.error || state.next != null)) item(key = "more") {
                    Box(Modifier.width(136.dp).height(CatalogCoverSize), contentAlignment = Alignment.Center) {
                        ExplorePageFooter(state, more)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ExploreCategoryPage(
    model: CodaModel, category: String, bottom: Dp, wide: Boolean, back: () -> Unit, open: (CatalogEntry) -> Unit,
    origin: String = "探索",
) {
    val state = exploreCategoryState(model, category)
    val tabVisible = LocalPhoneTabVisible.current
    LaunchedEffect(category, tabVisible, model.subscriptionSessionVersion) {
        if (tabVisible && category != "推荐歌单") model.loadExplorePlaylists(category)
    }
    Column(Modifier.fillMaxSize()) {
        val title = if (origin == "推荐") when (category) {
            "新碟" -> "新碟上架"
            "热门歌手" -> "推荐歌手"
            else -> category.substringAfter('/')
        } else category.substringAfter('/')
        CatalogBackBar(origin, title, back)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth
            LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = bottom + 16.dp)) {
                catalogGrid(state.entries, width, catalogInset(wide), open)
                item(key = "more") { ExplorePageFooter(state) { loadExploreCategory(model, category) } }
            }
        }
    }
}

private fun exploreCategoryState(model: CodaModel, category: String): CatalogPageState = if (category == "推荐歌单") {
    val discovery = model.discoveryContent(DiscoveryFeed.Playlists)
    CatalogPageState(discovery.entries, loading = discovery.loading, error = discovery.error != null)
} else model.explorePlaylistContent(category)

private fun loadExploreCategory(model: CodaModel, category: String) {
    if (category == "推荐歌单") model.loadDiscovery(DiscoveryFeed.Playlists, force = true)
    else model.loadExplorePlaylists(category, more = true)
}

@Composable
private fun ExplorePageFooter(state: CatalogPageState, load: () -> Unit) {
    if (state.loading || state.error || state.entries.isEmpty()) {
        FeedStatus(state.loading, state.error, if (state.entries.isEmpty()) "暂无歌单" else "", load)
    } else if (state.next != null) {
        if (LocalPhoneTabVisible.current) LaunchedEffect(state.next) { load() }
        Spacer(Modifier.height(1.dp))
    }
}
