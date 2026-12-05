package org.feoearth.coda

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import kotlinx.coroutines.CancellationException

@Composable
internal fun CollectionScreen(
    model: CodaModel, entry: CatalogEntry, section: ArtistSection?, modifier: Modifier, bottom: Dp, wide: Boolean,
    origin: String, back: () -> Unit, onColorScheme: (Boolean) -> Unit, current: Boolean,
    onAccount: () -> Unit, onDeleted: (CatalogEntry) -> Unit, openRelated: (CatalogEntry) -> Unit,
    openSection: (ArtistSection) -> Unit, showBack: Boolean = true,
    replacePlatform: (CatalogEntry) -> Unit,
) {
    val content = model.collectionContent(entry)
    val dark = isSystemInDarkTheme()
    if (section != null) {
        LaunchedEffect(current, dark) { if (current) onColorScheme(dark) }
        ArtistSectionPage(model, entry, section, modifier, bottom, wide, origin, back, openRelated)
        return
    }
    val artist = entry.kind == CatalogKind.Artists
    val subscriptionKind = entry.kind.takeIf {
        entry.provider in listOf(MusicProvider.Netease, MusicProvider.QQ, MusicProvider.Qishui) && (it == CatalogKind.Albums || it == CatalogKind.Artists)
    }
    LaunchedEffect(current, subscriptionKind, model.subscriptionSessionVersion) {
        if (current && subscriptionKind != null) model.loadSubscriptions(subscriptionKind)
    }
    val artwork = content.details.artwork ?: entry.artwork
    val appearance = rememberDetailAppearance(if (wide) null else artwork, dark)
    LaunchedEffect(current, appearance.dark) { if (current) onColorScheme(appearance.dark) }
    var filter by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val tracks = remember(content.tracks, filter) {
        val query = filter.trim()
        if (query.isEmpty()) content.tracks else content.tracks.filter { track ->
            track.title.contains(query, true) || track.artist.contains(query, true) || track.album.contains(query, true)
        }
    }
    val editable = model.canEditPlaylist(entry)
    val inset = catalogInset(wide)
    MaterialTheme(colorScheme = if (appearance.dark) CodaNight else CodaDay) {
        val colors = MaterialTheme.colorScheme
        GlassScene(inline = true, enabled = current && !wide) {
            Surface(modifier, color = colors.background, contentColor = colors.onBackground) {
                Box {
                    if (!wide) DetailBackdrop(appearance, Modifier.fillMaxSize().glassSource(inline = true))
                    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                        if (showBack) CatalogBackBar(if (wide) "" else origin, back = back)
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val width = maxWidth
                            LazyColumn(contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
                                item(key = "collection header") {
                                    if (!artist) SearchField(filter, { filter = it },
                                        if (entry.kind == CatalogKind.Albums) "在专辑中搜索" else "在歌单中搜索",
                                        { focus.clearFocus() }, Modifier.padding(horizontal = inset).padding(top = 8.dp),
                                        capsule = true, glass = true)
                                    CollectionHero(entry, content, artwork, width, wide) {
                                        CollectionActions(model, entry, content, subscriptionKind, editable, onAccount, onDeleted, replacePlatform)
                                    }
                                }
                                if (content.loading || content.error != null || tracks.isEmpty()) item(key = "track status") {
                                    FeedStatus(content.loading, content.error != null,
                                        if (filter.isBlank()) "暂无歌曲" else "没有找到相关曲目") {
                                        model.loadCollection(entry, refresh = true)
                                    }
                                }
                                if (artist) artistSections(model, entry, content.tracks, wide, openRelated, openSection)
                                else catalogTrackList(tracks, model, width, wide,
                                    remove = if (editable) ({ model.changeCloudPlaylist(entry, it, add = false) }) else null,
                                    ranks = content.details.ranks, source = entry.id.takeIf { entry.kind == CatalogKind.Playlists } ?: 0)
                                if (artist && entry.provider in listOf(MusicProvider.Netease, MusicProvider.QQ)) item(key = "similar artists") {
                                    SimilarArtistShelf(entry, wide, openRelated)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionHero(
    entry: CatalogEntry, content: CollectionState, artwork: String?, width: Dp, wide: Boolean,
    actions: @Composable () -> Unit,
) {
    val artist = entry.kind == CatalogKind.Artists
    val details = content.details
    val title = details.title ?: entry.title
    val subtitle = details.subtitle ?: entry.subtitle.ifBlank {
        if (artist) "歌手" else if (entry.kind == CatalogKind.Albums) content.tracks.firstOrNull()?.artist.orEmpty() else ""
    }
    val metadata = remember(entry, content) { collectionMetadata(entry, content) }
    val cover = Track("collection:${entry.id}", title, subtitle, artwork = artwork)
    CoverDetailHero(cover, metadata, width, wide, circularArtwork = artist,
        showsAvatar = !artist, avatar = details.avatar, actions = actions)
}

@Composable
internal fun CoverDetailHero(
    cover: Track, metadata: String, width: Dp, wide: Boolean,
    circularArtwork: Boolean, showsAvatar: Boolean, avatar: String? = null,
    actions: @Composable () -> Unit,
) {
    val shape = if (circularArtwork) CircleShape else RoundedCornerShape(12.dp)
    if (wide) {
        val size = (width * .30f).coerceIn(168.dp, 240.dp)
        Row(Modifier.fillMaxWidth().padding(horizontal = catalogInset(true)).padding(top = 16.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            DetailCoverArtwork(cover, Modifier.size(size), circularArtwork)
            Column(Modifier.weight(1f).heightIn(min = size)) {
                DetailInformation(cover.title, cover.artist, avatar, metadata, showsAvatar, centered = false)
                Spacer(Modifier.weight(1f).heightIn(min = 16.dp))
                actions()
            }
        }
    } else {
        val size = (width * .68f).coerceAtMost(300.dp)
        Column(Modifier.fillMaxWidth().padding(horizontal = catalogInset(false)).padding(vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            DetailCoverArtwork(cover, Modifier.size(size).shadow(18.dp, shape, clip = false), circularArtwork)
            Spacer(Modifier.height(24.dp))
            DetailInformation(cover.title, cover.artist, avatar, metadata, showsAvatar, centered = true)
            Spacer(Modifier.height(16.dp))
            actions()
        }
    }
}

@Composable
private fun DetailCoverArtwork(cover: Track, modifier: Modifier, circular: Boolean) {
    Artwork(cover, modifier, 12.dp, 1536, circular = circular) {
        Icon(PlayerIcons.Note, null, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = .14f))
    }
}

@Composable
private fun DetailInformation(
    title: String, subtitle: String, avatar: String?, metadata: String, showsAvatar: Boolean, centered: Boolean,
) {
    val alignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
    Column(Modifier.fillMaxWidth(), horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.semantics { heading() }, fontSize = 22.sp, lineHeight = 27.sp,
            fontWeight = FontWeight.Bold, textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showsAvatar) Artwork(Track("", subtitle, "", artwork = avatar), Modifier.size(24.dp), pixels = 80, circular = true)
            Text(subtitle, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (metadata.isNotBlank()) Text(metadata, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun collectionMetadata(entry: CatalogEntry, state: CollectionState): String {
    val details = state.details
    val size = details.trackCount ?: state.tracks.size.takeIf { !state.loading || it > 0 }
    val artist = entry.kind == CatalogKind.Artists
    val album = entry.kind == CatalogKind.Albums
    val duration = if (album) state.tracks.sumOf(Track::duration) else 0L
    return listOfNotNull(
        size?.let { if (artist && details.trackCount == null) "$it 首热门歌曲" else "$it 首歌曲" },
        details.albumCount?.let { "$it 张专辑" },
        duration.takeIf { it >= 60_000 }?.let { "${it / 60_000} 分钟" },
        if (album) dateOf(details.releaseTime.takeIf { it > 0 } ?: entry.releaseTime)?.toString() else null,
        (details.playCount.takeIf { it > 0 } ?: entry.playCount).takeIf { it > 0 && entry.kind == CatalogKind.Playlists }
            ?.let { "${playCountText(it)} 次播放" },
    ).joinToString(" · ")
}

@Composable
private fun CollectionActions(
    model: CodaModel, entry: CatalogEntry, content: CollectionState, subscriptionKind: CatalogKind?, editable: Boolean,
    onAccount: () -> Unit, onDeleted: (CatalogEntry) -> Unit, replacePlatform: (CatalogEntry) -> Unit,
) {
    val tracks = content.tracks
    val canSwitch = entry.kind == CatalogKind.Artists || entry.kind == CatalogKind.Albums
    var showPlatforms by remember(entry.searchKey()) { mutableStateOf(false) }
    if (showPlatforms && LocalPhoneTabVisible.current) {
        val credit = entry.subtitle.ifBlank {
            tracks.mapNotNull { LyricMatching.artists(it).firstOrNull()?.name }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
        }
        val page = if (entry.kind == CatalogKind.Albums) entry.copy(subtitle = credit,
            trackCount = maxOf(entry.trackCount, content.details.trackCount ?: 0, tracks.size)) else entry
        SearchVersionsDialog("切换平台", listOf(entry), { model.catalogSearch.versions(page) },
            CatalogEntry::provider, { if (it.provider != entry.provider) replacePlatform(it) },
            autoLoad = true) { showPlatforms = false }
    }
    val subscriptions = subscriptionKind?.let(model::subscriptionContent)
    val playlist = model.canSubscribePlaylist(entry)
    val saved = if (playlist) model.isPlaylistSubscribed(entry) else subscriptions?.entries?.any {
        if (entry.remoteKey != null) it.remoteKey == entry.remoteKey else it.id == entry.id
    } == true
    val saveLabel = when (entry.kind) {
        CatalogKind.Albums -> "收藏专辑"
        CatalogKind.Artists -> "关注歌手"
        else -> "收藏歌单"
    }
    val downloadable = tracks.any(model::canDownload)
    var menu by remember { mutableStateOf(false) }
    var batchDownload by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    val tabVisible = LocalPhoneTabVisible.current
    if (tabVisible && batchDownload) {
        val download = tracks.filter(model::canDownload)
            .filterNot { track -> model.downloaded.any { it.id == track.id } }
        AlertDialog(
            onDismissRequest = { batchDownload = false },
            title = { Text("下载 ${download.size} 首歌曲？") },
            text = { Text("下载将在非计量网络上进行。") },
            confirmButton = { TextButton(enabled = download.isNotEmpty(), onClick = {
                batchDownload = false
                model.downloadAll(download)
            }) { Text("下载") } },
            dismissButton = { TextButton(onClick = { batchDownload = false }) { Text("取消") } },
        )
    }
    if (tabVisible && confirmDelete) DeleteCloudPlaylistDialog(model, entry, onDeleted) { confirmDelete = false }
    if (tabVisible && rename) {
        var title by rememberSaveable(entry.id) { mutableStateOf(entry.title) }
        AlertDialog(onDismissRequest = { rename = false }, title = { Text("重命名歌单") },
            text = { OutlinedTextField(title, { if (it.length <= 20) title = it }, singleLine = true) },
            confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = {
                rename = false
                model.renameCloudPlaylist(entry, title)
            }) { Text("保存") } }, dismissButton = { TextButton(onClick = { rename = false }) { Text("取消") } })
    }

    DetailActionRow {
        DetailIconButton(
            if (saved) Icons.Default.Check else PlayerIcons.Star,
            if (saved) "取消$saveLabel" else saveLabel,
            enabled = (subscriptionKind != null || playlist) && !model.cloudLibraryUpdating && subscriptions?.loading != true,
        ) {
            when {
                model.profileNickname(entry.provider) == null -> onAccount()
                subscriptionKind != null && subscriptions?.error != null -> model.loadSubscriptions(subscriptionKind, refresh = true)
                subscriptionKind != null -> model.toggleSubscription(entry)
                entry.provider == MusicProvider.Netease && !model.cloudPlaylistsReady -> model.refreshCloudPlaylists()
                else -> model.togglePlaylistSubscription(entry)
            }
        }
        DetailPrimaryButton("播放", PlayerIcons.Play, Modifier.weight(1f), enabled = tracks.isNotEmpty()) {
            model.play(tracks, 0, source = entry.id.takeIf { entry.kind == CatalogKind.Playlists } ?: 0)
        }
        Box {
            val heartbeat = entry.provider == MusicProvider.Netease && entry.likedList && tracks.isNotEmpty()
            DetailIconButton(PlayerIcons.More, "更多操作", enabled = downloadable || editable || heartbeat || canSwitch) { menu = true }
            CodaMenu(menu, { menu = false }, "更多操作", anchorVisible = tabVisible && (downloadable || editable || heartbeat || canSwitch), width = 206.dp) {
                if (canSwitch) CodaMenuItem("切换平台") { menu = false; showPlatforms = true }
                if (heartbeat) CodaMenuItem("心动模式", icon = Icons.Default.Favorite) {
                    menu = false
                    model.playHeartbeat(entry, tracks.first())
                }
                if (downloadable) CodaMenuItem("下载全部", icon = PlayerIcons.Downloads) {
                    menu = false
                    batchDownload = true
                }
                if (editable) {
                    if (downloadable) CodaMenuDivider()
                    if (entry.provider == MusicProvider.QQ || entry.provider == MusicProvider.Qishui) CodaMenuItem("重命名歌单", enabled = !model.cloudLibraryUpdating) {
                        menu = false
                        rename = true
                    }
                    CodaMenuItem("删除歌单", destructive = true, enabled = !model.cloudLibraryUpdating) {
                        menu = false
                        confirmDelete = true
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeleteCloudPlaylistDialog(model: CodaModel, entry: CatalogEntry, onDeleted: (CatalogEntry) -> Unit, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("删除网易云歌单？") },
        text = { Text(entry.title) },
        confirmButton = { TextButton(enabled = !model.cloudLibraryUpdating && model.canEditPlaylist(entry), onClick = {
            dismiss()
            model.deleteCloudPlaylist(entry, onDeleted)
        }) { Text("删除") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun DetailActionRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.widthIn(max = 328.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Bottom, content = content)
}

@Composable
internal fun DetailPrimaryButton(
    title: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, action: () -> Unit,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val foreground = if (dark) Color.Black else Color.White
    val background = if (dark) Color.White else Color.Black
    Row(
        modifier.heightIn(min = 56.dp).clip(CircleShape)
            .background(background.copy(alpha = if (enabled) 1f else .35f))
            .clickable(enabled = enabled, role = Role.Button, onClick = action)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = foreground)
        Text(title, color = foreground, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun DetailIconButton(
    icon: ImageVector, label: String, enabled: Boolean = true, action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    CompatibleGlassSurface(Modifier.size(56.dp).clip(CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClick = action), interactive = enabled) {
        Icon(icon, label, Modifier.align(Alignment.Center).size(24.dp),
            tint = colors.onBackground.copy(alpha = if (enabled) 1f else .42f))
    }
}

private fun LazyListScope.artistSections(
    model: CodaModel, artist: CatalogEntry, tracks: List<Track>, wide: Boolean,
    open: (CatalogEntry) -> Unit, openSection: (ArtistSection) -> Unit,
) {
    val inset = catalogInset(wide)
    if (tracks.isNotEmpty()) {
        item(key = "hot songs title") { CatalogSectionHeader(ArtistSection.Songs.title, Modifier.padding(start = inset)) {
            openSection(ArtistSection.Songs)
        } }
        item(key = "hot songs") { CatalogTrackShelf(tracks, model, wide) }
    }
    val state = model.artistAlbumContent(artist)
    listOf(ArtistSection.Albums, ArtistSection.Singles).forEach { section ->
        val albums = state.entries.filter { it.isEPOrSingle == (section == ArtistSection.Singles) }
        if (albums.isNotEmpty()) item(key = section.name) {
            Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CatalogSectionHeader(section.title, Modifier.padding(start = inset)) { openSection(section) }
                LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(albums, key = { it.remoteKey ?: it.id.toString() }) { album ->
                        CatalogCoverCard(album, Modifier.width(CatalogCoverSize), open, dateOf(album.releaseTime)?.year?.toString())
                    }
                    if (state.next != null || state.loading || state.error) item(key = "more") {
                        Box(Modifier.width(116.dp).height(CatalogCoverSize), contentAlignment = Alignment.Center) {
                            when {
                                state.loading || state.error -> FeedStatus(state.loading, state.error, "") {
                                    model.loadArtistAlbums(artist, more = true)
                                }
                                else -> if (LocalPhoneTabVisible.current) LaunchedEffect(state.next) {
                                    model.loadArtistAlbums(artist, more = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (state.entries.isEmpty() && (state.loading || state.error)) item(key = "album status") {
        FeedStatus(state.loading, state.error, "") { model.loadArtistAlbums(artist, more = true) }
    }
}

@Composable
private fun ArtistSectionPage(
    model: CodaModel, entry: CatalogEntry, section: ArtistSection, modifier: Modifier, bottom: Dp, wide: Boolean,
    origin: String, back: () -> Unit, open: (CatalogEntry) -> Unit,
) {
    val albumState = model.artistAlbumContent(entry)
    val songs = model.collectionContent(entry)
    Column(modifier.background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding()) {
        CatalogBackBar(if (wide) "" else origin, section.title, back)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth
            LazyColumn(contentPadding = PaddingValues(top = 16.dp, bottom = bottom + 16.dp)) {
                if (section == ArtistSection.Songs) {
                    catalogTrackList(songs.tracks, model, width, wide)
                    if (songs.loading || songs.error != null || songs.tracks.isEmpty()) item {
                        FeedStatus(songs.loading, songs.error != null, "暂无歌曲") { model.loadCollection(entry, refresh = true) }
                    }
                } else {
                    val albums = albumState.entries.filter { it.isEPOrSingle == (section == ArtistSection.Singles) }
                    catalogGrid(albums, width, catalogInset(wide), open) { dateOf(it.releaseTime)?.year?.toString() }
                    item(key = "more") {
                        when {
                            albumState.loading || albumState.error -> FeedStatus(albumState.loading, albumState.error, "") {
                                model.loadArtistAlbums(entry, more = true)
                            }
                            albumState.next != null -> TextButton(onClick = { model.loadArtistAlbums(entry, more = true) },
                                modifier = Modifier.fillMaxWidth()) {
                                Text("加载更多")
                            }
                            albums.isEmpty() -> FeedStatus(false, false, "暂无内容") {}
                        }
                    }
                }
            }
        }
    }
}

private data class DetailAppearance(val dark: Boolean, val background: Color, val artwork: ImageBitmap? = null)

@Composable
private fun rememberDetailAppearance(url: String?, systemDark: Boolean): DetailAppearance {
    val context = LocalContext.current
    val neutral = if (systemDark) .16f else .88f
    val fallback = remember(systemDark) { DetailAppearance(systemDark, Color(neutral, neutral, neutral)) }
    val state = produceState(fallback, url, systemDark) {
        value = fallback
        if (url == null) return@produceState
        try {
            val request = ImageRequest.Builder(context).data(coverUrl(url, 128))
                .size(32, 32).precision(Precision.EXACT).allowHardware(false).build()
            val bitmap = context.imageLoader.execute(request).image?.toBitmap() ?: return@produceState
            val sample = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
            val pixels = IntArray(64)
            sample.getPixels(pixels, 0, 8, 0, 0, 8, 8)
            val red = pixels.sumOf(android.graphics.Color::red) / (64f * 255)
            val green = pixels.sumOf(android.graphics.Color::green) / (64f * 255)
            val blue = pixels.sumOf(android.graphics.Color::blue) / (64f * 255)
            val dark = red * .2126f + green * .7152f + blue * .0722f < .52f
            val weight = if (dark) .38f else .30f
            val base = if (dark) .055f * .62f else .94f * .70f
            value = DetailAppearance(dark, Color(red * weight + base, green * weight + base, blue * weight + base),
                sample.asImageBitmap())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // A failed cover still uses the system-colored detail surface.
        }
    }
    return state.value
}

@Composable
private fun DetailBackdrop(appearance: DetailAppearance, modifier: Modifier) {
    Crossfade(appearance, modifier, animationSpec = tween(400), label = "Detail artwork") { palette ->
        Box(Modifier.fillMaxSize().background(palette.background)) {
            palette.artwork?.let {
                Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                    alpha = .22f, filterQuality = FilterQuality.High)
            }
            val overlay = if (palette.dark) Color.Black else Color.White
            val opacities = if (palette.dark) listOf(.08f, .24f, .40f) else listOf(.06f, .16f, .30f)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(opacities.map { overlay.copy(alpha = it) })))
        }
    }
}
