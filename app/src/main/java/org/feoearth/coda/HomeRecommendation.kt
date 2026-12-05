// SPDX-License-Identifier: AGPL-3.0-or-later
// Recommendation shelves adapted from Coda v0.1.4's HomeView and shared home components.
package org.feoearth.coda

import android.animation.ValueAnimator
import android.text.format.DateFormat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.flow.first

private val HomeSectionSpacing = 32.dp
private val HomeHeaderSpacing = 16.dp
private val HomeSongColumnWidth = 357.dp
private val HomeCoverShape = ContinuousArtworkShape(CatalogCoverRadius)
internal val HomeChartRankWidth = 52.dp

@Composable
internal fun homeTrackHeight() = with(LocalDensity.current) { 64.dp * fontScale.coerceAtLeast(1f) }

@Composable
internal fun homeTrackArtworkSize() = with(LocalDensity.current) { 48.dp * fontScale.coerceAtLeast(1f) }

private data class HomeLayout(val inset: Dp, val width: Dp, val wide: Boolean) {
    val trackInset = inset - 12.dp
    val available = (width - trackInset * 2).coerceAtLeast(1.dp)

    fun trackColumnWidth(hasMoreColumns: Boolean): Dp {
        val peek = if (!wide && hasMoreColumns) 20.dp else 0.dp
        return minOf(HomeSongColumnWidth, available - peek).coerceAtLeast(1.dp)
    }
}

internal fun homeChartOrder(charts: List<CatalogEntry>): List<CatalogEntry> {
    if (charts.firstOrNull()?.provider != MusicProvider.Netease) return charts
    val leading = listOf(19_723_756L, 3_778_678L, 3_779_629L).mapNotNull { id ->
        charts.firstOrNull { it.id == id }
    }
    return (leading + charts).distinctBy(CatalogEntry::id)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecommendationHome(
    model: CodaModel, bottom: Dp, wide: Boolean, openPage: (PhonePage) -> Unit,
    openCategory: (String) -> Unit, openCollection: (CatalogEntry) -> Unit, openAccount: () -> Unit,
) {
    val provider = model.pageProvider
    val account = model.homeAccountState(provider)
    val version = model.subscriptionSessionVersion
    val visible = LocalPhoneTabVisible.current
    val netease = provider == MusicProvider.Netease
    val signedIn = account == HomeAccountState.SignedIn
    val hasLikes = if (netease) model.cloudLikedIDs.isNotEmpty() else model.qqLikedIDs.isNotEmpty()
    val currentSeed = model.current?.takeIf { it.libraryProvider == provider }?.id
    val charts = remember(provider, model.charts) { homeChartOrder(model.charts.filter { it.provider == provider }) }
    val songFeeds = remember(provider) { provider.homeDiscoveryFeeds(songRows = true) }
    val coverFeeds = remember(provider) { provider.homeDiscoveryFeeds(songRows = false) }
    var refreshing by remember(provider, version) { mutableStateOf(false) }
    val list = rememberLazyListState()

    LaunchedEffect(visible, provider, account, version) {
        if (visible && account != HomeAccountState.Restoring) model.loadHomeRecommendations()
    }
    LaunchedEffect(visible, provider, account, version, hasLikes, currentSeed) {
        if (visible && account != HomeAccountState.Restoring) model.loadPersonalSuggestions()
    }
    LaunchedEffect(visible, netease, signedIn, version, if (netease) model.cloudLikedIDs else null) {
        if (visible && netease && signedIn) model.loadHomeLikedCovers()
    }
    LaunchedEffect(visible, version, charts) {
        if (visible) charts.take(3).forEach { model.loadHomeChartPreview(it) }
    }
    LaunchedEffect(refreshing, account) {
        if (refreshing) {
            snapshotFlow {
                val feeds = songFeeds + coverFeeds.filter { it != DiscoveryFeed.Radios || signedIn } +
                    listOf(DiscoveryFeed.LikedSuggestions, DiscoveryFeed.SongSuggestions) +
                    if (signedIn) listOf(DiscoveryFeed.Daily) else emptyList()
                feeds.any { model.discoveryContent(it).loading } ||
                    model.homeChartsLoading() || model.explorePlaylistContent("新碟").loading ||
                    model.explorePlaylistContent("热门歌手").loading || netease && signedIn && model.homeRadar.loading
            }.first { !it }
            refreshing = false
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val layout = HomeLayout(catalogInset(wide), maxWidth, wide)
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                if (visible && !refreshing && account != HomeAccountState.Restoring) {
                    refreshing = true
                    model.loadHomeRecommendations(force = true)
                    if (netease && signedIn) model.loadHomeLikedCovers(force = true)
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().clipToBounds(), state = list,
                contentPadding = PaddingValues(top = if (wide) 16.dp else 0.dp, bottom = bottom + layout.inset - 8.dp),
                verticalArrangement = Arrangement.spacedBy(HomeSectionSpacing),
            ) {
                item(key = "features") {
                    Column {
                        if (!wide) Box(Modifier.padding(horizontal = layout.inset)) { PageTitle("推荐") }
                        when {
                            account == HomeAccountState.Restoring && netease -> HomeFeatureSkeleton(layout)
                            account == HomeAccountState.Restoring || signedIn && !netease ->
                                HomeDailySongRows(model, layout, { openPage(PhonePage.Daily) })
                            !signedIn -> HomeLoginPrompt(provider, account,
                                "${PhonePage.Daily.titleFor(provider)}、私人推荐等内容需登录后查看",
                                Modifier.padding(horizontal = layout.inset), openAccount = openAccount)
                            else -> HomeFeatures(model, layout, { openPage(PhonePage.Daily) }, openCollection)
                        }
                    }
                }
                item(key = DiscoveryFeed.LikedSuggestions.name) {
                    HomeSongRecommendations(model, DiscoveryFeed.LikedSuggestions, account, layout,
                        { openPage(PhonePage.LikedSuggestions) }, openAccount)
                }
                item(key = DiscoveryFeed.SongSuggestions.name) {
                    HomeSongRecommendations(model, DiscoveryFeed.SongSuggestions, account, layout,
                        { openPage(PhonePage.SongSuggestions) }, openAccount)
                }
                items(songFeeds, key = { it.name }) { feed ->
                    HomeDiscoverySection(model, feed, account, layout, openPage, openCollection, openAccount)
                }
                item(key = "charts") {
                    HomeToplistsSection(model, charts, layout, { openPage(PhonePage.Charts) }, openCollection)
                }
                items(coverFeeds, key = { it.name }) { feed ->
                    HomeDiscoverySection(model, feed, account, layout, openPage, openCollection, openAccount)
                }
                item(key = "albums") {
                    HomeCatalogSection(model, layout, artist = false, openCategory, openCollection)
                }
                item(key = "artists") {
                    HomeCatalogSection(model, layout, artist = true, openCategory, openCollection)
                }
            }
        }
    }
}

@Composable
private fun HomeDailySongRows(model: CodaModel, layout: HomeLayout, open: () -> Unit) {
    val daily = model.discoveryContent(DiscoveryFeed.Daily)
    val provider = model.pageProvider
    val canPlayRadio = model.homeAccountState(provider) == HomeAccountState.SignedIn
    Column(verticalArrangement = Arrangement.spacedBy(HomeHeaderSpacing)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = layout.inset),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeSectionHeader("每日 30 首", Modifier.weight(1f), open = open)
            HomeRadioButton("猜你喜欢", PlayerIcons.Note, canPlayRadio) { model.startRadio(provider, guess = true) }
            HomeRadioButton("私人漫游", PlayerIcons.Radio, canPlayRadio) { model.startRadio(provider) }
        }
        Column {
            HomeDivider(Modifier.padding(horizontal = layout.inset).padding(bottom = 12.dp))
            HomeLoadingCrossfade(daily.loading && daily.tracks.isEmpty()) { loading ->
                when {
                    loading -> HomeSongSkeleton(layout)
                    daily.tracks.isNotEmpty() -> HomeSongShelf(daily.tracks, model, layout)
                    else -> HomeStatus("暂无每日推荐", daily.error, 120.dp) {
                        model.loadDiscovery(DiscoveryFeed.Daily, force = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeRadioButton(title: String, icon: ImageVector, enabled: Boolean, play: () -> Unit) {
    val tint = CodaRed.copy(alpha = if (enabled) 1f else .5f)
    Row(
        Modifier.clip(CircleShape).background(CodaRed.copy(alpha = .12f))
            .clickable(enabled = enabled, role = Role.Button, onClick = play)
            .heightIn(min = 30.dp).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = tint)
        Text(title, color = tint, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun HomeFeatures(
    model: CodaModel, layout: HomeLayout, openDaily: () -> Unit, openCollection: (CatalogEntry) -> Unit,
) {
    val radar = model.homeRadar
    val daily = model.discoveryContent(DiscoveryFeed.Daily)
    val covers = model.homeLikedCovers
    val date = LocalDate.now()
    val dateText = remember(date) {
        val locale = Locale.getDefault()
        date.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMdd"), locale))
    }
    val columns = maxOf(3, (3 + radar.entries.size + 1) / 2)
    HomeLoadingCrossfade(radar.entries.isEmpty() && (radar.loading || daily.loading && daily.tracks.isEmpty())) { loading ->
        if (loading) {
            HomeFeatureSkeleton(layout)
        } else Column {
            LazyRow(
                modifier = Modifier.fillMaxWidth().height(CatalogCoverSize * 2 + 16.dp),
                contentPadding = PaddingValues(horizontal = layout.inset),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(columns) { column ->
                    Column(Modifier.width(CatalogCoverSize), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        when (column) {
                            0 -> HomeFeatureCard("每日推荐", "根据你的口味每天更新", artwork = daily.tracks.firstOrNull()?.artwork,
                                date = dateText, open = openDaily)
                            1 -> HomeFeatureCard("私人漫游", "随机探索", icon = PlayerIcons.Radio,
                                collage = covers.take(12)) { model.startRadio(MusicProvider.Netease) }
                            2 -> HomeFeatureCard("心动模式", "只听喜欢的", icon = Icons.Default.Favorite,
                                collage = (if (covers.size > 12) covers.drop(12) else covers.asReversed()).take(12),
                                open = model::startHomeHeartbeat)
                            else -> HomeRadarCard(radar.entries[column - 3], openCollection)
                        }
                        radar.entries.getOrNull(columns - 3 + column)?.let { HomeRadarCard(it, openCollection) }
                    }
                }
            }
            if (radar.error != null || daily.error != null) {
                HomeStatus("", "部分推荐刷新失败，请重试", 64.dp) { model.loadHomeRecommendations(force = true) }
            }
        }
    }
}

@Composable
private fun HomeRadarCard(entry: CatalogEntry, open: (CatalogEntry) -> Unit) {
    HomeFeatureCard(entry.title, entry.subtitle.ifBlank { "为你推荐的专属雷达" }, artwork = entry.artwork) { open(entry) }
}

@Composable
private fun HomeFeatureCard(
    title: String, subtitle: String, artwork: String? = null, date: String? = null,
    icon: ImageVector? = null, collage: List<String>? = null, open: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val usesWhite = collage != null || artwork != null || date != null
    val foreground = if (usesWhite) Color.White else colors.onSurface
    val surface = when {
        date != null -> Color(0xFF474747)
        colors.background == Color.Black -> Color(0xFF1B1B1E)
        else -> Color.White
    }
    Box(
        Modifier.size(CatalogCoverSize).homeCardClick(open).clip(HomeCoverShape).background(surface)
            .then(if (usesWhite) Modifier else Modifier.border(.5.dp, foreground.copy(alpha = .08f), HomeCoverShape)),
    ) {
        when {
            collage != null -> HomeCollage(collage)
            artwork != null -> Artwork(Track("", title, "", artwork = artwork), Modifier.matchParentSize(),
                radius = 0.dp, placeholder = {})
        }
        if (artwork != null || collage != null) {
            val alpha = if (collage != null) .18f to .76f else .20f to .72f
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = alpha.first), Color.Black.copy(alpha = alpha.second)),
            )))
        }
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (date != null) {
                Text(date, color = Color.White.copy(alpha = .85f), fontSize = 15.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1)
            } else if (icon != null) {
                Box(Modifier.size(28.dp).background(Color.White.copy(alpha = .20f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(15.dp), tint = Color.White)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(title, color = foreground, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = if (usesWhite) Color.White.copy(alpha = .85f) else colors.onSurfaceVariant,
                fontSize = 17.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HomeCollage(covers: List<String>) {
    val tile = (CatalogCoverSize - 6.dp) / 3
    Box(Modifier.fillMaxSize().clipToBounds().background(Brush.linearGradient(
        listOf(Color(0xFF52404A), Color(0xFF292929)),
    ))) {
        if (covers.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(3) { column ->
                    Column(
                        Modifier.width(tile).wrapContentHeight(Alignment.Top, unbounded = true)
                            .offset(y = tile * if (column == 1) -.55f else -.15f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        repeat(4) { row ->
                            val url = covers[(column * 4 + row) % covers.size]
                            Artwork(remember(url) { Track("", "", "", artwork = url) }, Modifier.size(tile),
                                radius = 4.dp, pixels = 256, continuous = true, placeholder = {})
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSongRecommendations(
    model: CodaModel, feed: DiscoveryFeed, account: HomeAccountState, layout: HomeLayout,
    open: () -> Unit, openAccount: () -> Unit,
) {
    val state = model.discoveryContent(feed)
    val liked = feed == DiscoveryFeed.LikedSuggestions
    val title = state.seed?.let { "根据「${it.title}」为你推荐" } ?: feed.title
    HomeSection(title, layout, open) {
        HomeDivider(Modifier.padding(horizontal = layout.inset).padding(bottom = 12.dp))
        if (liked && account != HomeAccountState.SignedIn && account != HomeAccountState.Restoring) {
            HomeLoginPrompt(model.pageProvider, account, "根据你收藏的歌曲推荐相似音乐",
                Modifier.padding(horizontal = layout.inset + 16.dp), minHeight = 216.dp, openAccount = openAccount)
        } else {
            HomeLoadingCrossfade(state.loading && state.tracks.isEmpty()) { loading ->
                when {
                    loading -> HomeSongSkeleton(layout)
                    state.tracks.isNotEmpty() -> HomeSongShelf(state.tracks, model, layout)
                    else -> HomeStatus(
                        if (liked) "收藏一些喜欢的歌曲，发现更多相似音乐" else "播放一首歌曲，发现更多相似音乐",
                        state.error?.let { "推荐加载失败，请重试" }, 216.dp,
                    ) { model.loadPersonalSuggestions(force = true) }
                }
            }
        }
    }
}

@Composable
private fun HomeDiscoverySection(
    model: CodaModel, feed: DiscoveryFeed, account: HomeAccountState, layout: HomeLayout,
    openPage: (PhonePage) -> Unit, openCollection: (CatalogEntry) -> Unit, openAccount: () -> Unit,
) {
    val page = when (feed) {
        DiscoveryFeed.Trending -> PhonePage.Trending
        DiscoveryFeed.NewSongs -> PhonePage.NewSongs
        DiscoveryFeed.Regional -> PhonePage.Regional
        DiscoveryFeed.Radios -> PhonePage.Radios
        else -> PhonePage.Playlists
    }
    val state = model.discoveryContent(feed)
    val radios = feed == DiscoveryFeed.Radios
    HomeSection(feed.title, layout, { openPage(page) }) {
        if (radios && account != HomeAccountState.SignedIn && account != HomeAccountState.Restoring) {
            HomeLoginPrompt(model.pageProvider, account, "「${feed.title}」为个性化内容，需登录后查看",
                Modifier.padding(horizontal = layout.inset), openAccount = openAccount)
        } else {
            HomeLoadingCrossfade(state.loading && state.entries.isEmpty() && state.tracks.isEmpty()) { loading ->
                Column {
                    when {
                        loading && radios -> HomeProgress(120.dp, "正在加载电台")
                        loading -> HomeSongSkeleton(layout)
                        state.tracks.isNotEmpty() -> {
                            HomeDivider(Modifier.padding(horizontal = layout.inset).padding(bottom = 12.dp))
                            HomeSongShelf(state.tracks, model, layout)
                        }
                        state.entries.isNotEmpty() -> HomeCoverShelf(state.entries, layout, openCollection,
                            showSubtitle = radios)
                        state.error == null -> HomeStatus("暂无内容", null, 120.dp) {}
                    }
                    if (!loading && state.error != null) HomeStatus("", "推荐加载失败，请重试", 64.dp) {
                        model.loadDiscovery(feed, force = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSongShelf(tracks: List<Track>, model: CodaModel, layout: HomeLayout) {
    val rows = minOf(3, tracks.size)
    val width = layout.trackColumnWidth(tracks.size > rows)
    LazyRow(
        contentPadding = PaddingValues(horizontal = layout.trackInset),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        items((tracks.size + rows - 1) / rows, key = { column -> tracks[column * rows].id }) { column ->
            Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                val first = column * rows
                for (index in first until minOf(first + rows, tracks.size)) {
                    key(tracks[index].id) {
                        TrackRow(tracks[index], model, { model.play(tracks, index) }, libraryStyle = true, homeStyle = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeToplistsSection(
    model: CodaModel, charts: List<CatalogEntry>, layout: HomeLayout,
    openCharts: () -> Unit, openCollection: (CatalogEntry) -> Unit,
) {
    val initialLoading = model.homeChartsLoading() && charts.isEmpty() || charts.take(3).any { entry ->
        val preview = model.homeChartPreview(entry)
        preview.loading && preview.tracks.isEmpty()
    }
    HomeSection("排行榜", layout, openCharts, bold = true) {
        HomeLoadingCrossfade(initialLoading) { loading ->
            when {
                loading -> HomeSongSkeleton(layout, rows = 10, label = "正在加载排行榜")
                charts.isEmpty() -> HomeStatus("暂无排行榜", if (model.chartError) "排行榜加载失败" else null, 120.dp) {
                    model.loadCharts(model.pageProvider, force = true)
                }
                else -> {
                    val columnWidth = layout.trackColumnWidth(charts.size > 1)
                    LazyRow(contentPadding = PaddingValues(horizontal = layout.trackInset),
                        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        items(charts, key = { it.id }) { chart ->
                            HomeToplistPreview(chart, model, columnWidth, openCollection)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeToplistPreview(chart: CatalogEntry, model: CodaModel, width: Dp, open: (CatalogEntry) -> Unit) {
    val visible = LocalPhoneTabVisible.current
    LaunchedEffect(visible, chart, model.subscriptionSessionVersion) {
        if (visible) model.loadHomeChartPreview(chart)
    }
    val preview = model.homeChartPreview(chart)
    val rowHeight = homeTrackHeight()
    val bodyHeight = rowHeight * 10 + 9.dp
    Column(Modifier.width(width)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open(chart) }
                .height(rowHeight).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(chart.displayTrack(), Modifier.size(homeTrackArtworkSize()), pixels = 160, continuous = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(chart.title, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (chart.provider == MusicProvider.Netease && chart.subtitle.isNotBlank()) {
                    Text(chart.subtitle, fontSize = 15.sp, lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.width(HomeChartRankWidth), contentAlignment = Alignment.Center) { HomeChevron() }
        }
        HomeDivider(Modifier.padding(horizontal = 12.dp).padding(vertical = 8.dp))
        when {
            preview.tracks.isNotEmpty() -> Column(Modifier.heightIn(min = bodyHeight),
                verticalArrangement = Arrangement.spacedBy(1.dp)) {
                preview.tracks.forEachIndexed { index, track ->
                    key(track.id) {
                        val rank = preview.ranks[track.id]?.copy(position = index + 1) ?: ChartRank(index + 1)
                        TrackRow(track, model, { model.play(preview.tracks, index, source = chart.id) },
                            libraryStyle = true, rank = rank, homeStyle = true)
                    }
                }
            }
            preview.loading -> HomeProgress(bodyHeight, "正在加载榜单")
            else -> HomeStatus("暂无榜单歌曲", preview.error, bodyHeight) { model.loadHomeChartPreview(chart, force = true) }
        }
    }
}

@Composable
private fun HomeCatalogSection(
    model: CodaModel, layout: HomeLayout, artist: Boolean,
    openCategory: (String) -> Unit, openCollection: (CatalogEntry) -> Unit,
) {
    val category = if (artist) "热门歌手" else "新碟"
    val title = if (artist) "推荐歌手" else "新碟上架"
    val state = model.explorePlaylistContent(category)
    if (!state.loading && !state.error && state.entries.isEmpty()) return
    HomeSection(title, layout, { openCategory(category) }) {
        HomeLoadingCrossfade(state.loading && state.entries.isEmpty()) { loading ->
            when {
                loading -> HomeCoverSkeleton(layout, circular = artist)
                state.entries.isEmpty() -> HomeStatus("", "${title}加载失败", 120.dp) {
                    model.loadExplorePlaylists(category, refresh = true, albumPageSize = 20)
                }
                artist -> LazyRow(
                    contentPadding = PaddingValues(horizontal = layout.inset),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.entries, key = { it.remoteKey ?: it.id.toString() }) { HomeArtistCard(it, openCollection) }
                }
                else -> HomeCoverShelf(state.entries, layout, openCollection, showSubtitle = true, page = state) {
                    model.loadExplorePlaylists(category, more = true, albumPageSize = 20)
                }
            }
        }
        if (state.error && !state.continuing && state.entries.isNotEmpty()) {
            HomeStatus("", "${title}刷新失败", 64.dp) {
                model.loadExplorePlaylists(category, refresh = true, albumPageSize = 20)
            }
        }
    }
}

@Composable
private fun HomeCoverShelf(
    entries: List<CatalogEntry>, layout: HomeLayout, open: (CatalogEntry) -> Unit, showSubtitle: Boolean,
    page: CatalogPageState? = null, more: (() -> Unit)? = null,
) {
    val scroll = rememberLazyListState()
    val visible = LocalPhoneTabVisible.current
    val columns = (entries.size + 1) / 2
    val threshold = with(LocalDensity.current) { 80.dp.roundToPx() }
    val loadMore by rememberUpdatedState(more)
    LaunchedEffect(visible, page?.next, page?.loading, page?.error, columns, threshold) {
        if (!visible || page?.next == null || page.loading || page.error || loadMore == null) return@LaunchedEffect
        snapshotFlow {
            val info = scroll.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last != null && last.index == columns - 1 && last.offset + last.size <= info.viewportEndOffset + threshold
        }.first { it }
        loadMore?.invoke()
    }
    LazyRow(state = scroll, contentPadding = PaddingValues(horizontal = layout.inset),
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        items(columns, key = { column -> entries[column * 2].let { it.remoteKey ?: it.id.toString() } }) { column ->
            Column(Modifier.width(CatalogCoverSize), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                for (index in column * 2 until minOf(column * 2 + 2, entries.size)) {
                    val entry = entries[index]
                    CatalogCoverCard(entry, Modifier.fillMaxWidth(), open,
                        subtitle = entry.subtitle.takeIf { showSubtitle }, homeStyle = true,
                        reserveTitleSpace = true, reserveSubtitleSpace = showSubtitle)
                }
            }
        }
        if (page?.loading == true && page.continuing) item(key = "more loading") {
            HomeShimmer("正在加载更多") {
                Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    repeat(2) { HomeCoverPlaceholder(circular = false, width = CatalogCoverSize, continuing = true) }
                }
            }
        } else if (page?.error == true && page.continuing && more != null) item(key = "more retry") {
            TextButton(onClick = more) { Text("加载更多失败，点击重试") }
        }
    }
}

@Composable
private fun HomeArtistCard(entry: CatalogEntry, open: (CatalogEntry) -> Unit) {
    Column(
        Modifier.width(140.dp).homeCardClick { open(entry) },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(128.dp)) {
            Artwork(entry.displayTrack(), Modifier.matchParentSize(), pixels = 256, circular = true)
            Box(Modifier.matchParentSize().border(.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), CircleShape))
        }
        Text(entry.title, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun HomeSection(
    title: String, layout: HomeLayout, open: () -> Unit, bold: Boolean = false, content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(HomeHeaderSpacing)) {
        HomeSectionHeader(title, Modifier.padding(horizontal = layout.inset), bold, open)
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun HomeSectionHeader(title: String, modifier: Modifier = Modifier, bold: Boolean = false, open: () -> Unit) {
    Row(modifier.clickable(role = Role.Button, onClick = open).heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(if (bold) 8.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f, fill = false).semantics { heading() },
            fontSize = 22.sp, lineHeight = 28.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        HomeChevron()
    }
}

@Composable
private fun HomeChevron() {
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(17.dp), tint = CodaRed)
}

@Composable
internal fun Modifier.homeCardClick(open: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState()
    return graphicsLayer { alpha = if (pressed.value) .8f else 1f }
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = open)
}

@Composable
private fun HomeDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier, thickness = .5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
}

@Composable
internal fun HomeLoginPrompt(
    provider: MusicProvider, account: HomeAccountState, message: String, modifier: Modifier = Modifier,
    minHeight: Dp = 160.dp, openAccount: () -> Unit,
) {
    val expired = account == HomeAccountState.Expired
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().padding(16.dp).heightIn(min = minHeight),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.Default.AccountCircle, null, Modifier.size(32.dp), tint = colors.onSurface.copy(alpha = .3f))
        Text(if (expired) "${provider.label}登录已失效" else "登录${provider.label}后查看",
            fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(message, color = colors.onSurfaceVariant, fontSize = 15.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
        Button(onClick = openAccount, modifier = Modifier.padding(top = 8.dp), shape = ContinuousArtworkShape(8.dp),
            colors = ButtonDefaults.buttonColors(containerColor = CodaRed, contentColor = Color.White)) {
            Text(if (expired) "重新登录" else "登录${provider.label}", fontSize = 15.sp)
        }
    }
}

@Composable
private fun HomeStatus(message: String, error: String?, height: Dp, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = height).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(error ?: message, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp,
            lineHeight = 20.sp, textAlign = TextAlign.Center)
        if (error != null) TextButton(onClick = retry) { Text("重试", color = CodaRed, fontSize = 15.sp) }
    }
}

@Composable
private fun HomeProgress(height: Dp, label: String) {
    Box(Modifier.fillMaxWidth().heightIn(min = height).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), color = CodaRed, strokeWidth = 2.dp)
    }
}

@Composable
private fun HomeLoadingCrossfade(loading: Boolean, content: @Composable (Boolean) -> Unit) {
    Crossfade(loading, animationSpec = tween(250), label = "推荐加载", content = content)
}

@Composable
internal fun SearchSongSkeleton(width: Dp, wide: Boolean, rows: Int) {
    HomeSongSkeleton(HomeLayout(catalogInset(wide), width, wide), rows, label = "正在搜索歌曲")
}

@Composable
private fun HomeSongSkeleton(layout: HomeLayout, rows: Int = 3, label: String = "正在加载歌曲") {
    val width = layout.trackColumnWidth(hasMoreColumns = true)
    val columns = ceil((layout.available / (HomeSongColumnWidth + 24.dp)).toDouble()).toInt().coerceAtLeast(1) + 1
    HomeShimmer(label) {
        LazyRow(contentPadding = PaddingValues(horizontal = layout.trackInset), userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            items(columns) {
                Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    repeat(rows) {
                        Row(Modifier.fillMaxWidth().height(homeTrackHeight()).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            HomePlaceholder(Modifier.size(homeTrackArtworkSize()), ContinuousArtworkShape(6.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                HomePlaceholder(Modifier.fillMaxWidth().height(20.dp), ContinuousArtworkShape(4.dp))
                                HomePlaceholder(Modifier.widthIn(max = 140.dp).fillMaxWidth().height(16.dp),
                                    ContinuousArtworkShape(4.dp))
                            }
                            HomePlaceholder(Modifier.width(30.dp).height(10.dp), ContinuousArtworkShape(3.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeFeatureSkeleton(layout: HomeLayout) {
    HomeShimmer("正在加载推荐卡片") {
        LazyRow(contentPadding = PaddingValues(horizontal = layout.inset), userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(6) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    repeat(2) { HomePlaceholder(Modifier.size(CatalogCoverSize), HomeCoverShape) }
                }
            }
        }
    }
}

@Composable
private fun HomeCoverSkeleton(layout: HomeLayout, circular: Boolean) {
    HomeShimmer(if (circular) "正在加载推荐歌手" else "正在加载新碟") {
        LazyRow(contentPadding = PaddingValues(horizontal = layout.inset), userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(6) { HomeCoverPlaceholder(circular, CatalogCoverSize) }
        }
    }
}

@Composable
private fun HomeCoverPlaceholder(circular: Boolean, width: Dp, continuing: Boolean = false) {
    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HomePlaceholder(Modifier.size(width), if (circular) CircleShape else HomeCoverShape)
        HomePlaceholder(Modifier.width(if (continuing) width * .8f else width)
            .height(if (continuing) 16.dp else 14.dp), ContinuousArtworkShape(4.dp))
        HomePlaceholder(Modifier.width(if (continuing) width * .6f else 100.dp)
            .height(if (continuing) 12.dp else 11.dp), ContinuousArtworkShape(4.dp))
    }
}

private val LocalHomeShimmer = compositionLocalOf<State<Float>?> { null }

@Composable
private fun HomeShimmer(label: String, content: @Composable () -> Unit) {
    val sweep = if (LocalPhoneTabVisible.current && ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "推荐骨架").animateFloat(
            initialValue = -.6f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 1500, easing = LinearEasing)),
            label = "扫光",
        )
    } else null
    CompositionLocalProvider(LocalHomeShimmer provides sweep) {
        Box(Modifier.clearAndSetSemantics { contentDescription = label }) { content() }
    }
}

@Composable
private fun HomePlaceholder(modifier: Modifier, shape: Shape) {
    val tint = MaterialTheme.colorScheme.onSurface
    val sweep = LocalHomeShimmer.current
    Box(modifier.clip(shape).background(tint.copy(alpha = .06f)).drawWithCache {
        val sweepWidth = size.width * .6f
        val brush = Brush.horizontalGradient(listOf(Color.Transparent, tint.copy(alpha = .08f), Color.Transparent),
            endX = sweepWidth)
        onDrawBehind {
            if (sweep != null) translate(left = size.width * sweep.value) {
                drawRect(brush, size = Size(sweepWidth, size.height))
            }
        }
    })
}
