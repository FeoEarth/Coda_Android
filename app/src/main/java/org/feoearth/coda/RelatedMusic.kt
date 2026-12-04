package org.feoearth.coda

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

private data class QQRelatedSongContent(
    val versions: List<Track> = emptyList(),
    val similar: List<Track> = emptyList(),
    val playlists: List<CatalogEntry> = emptyList(),
    val labels: List<String> = emptyList(),
    val favorites: Long? = null,
)

@Composable
internal fun SimilarArtistShelf(entry: CatalogEntry, wide: Boolean, open: (CatalogEntry) -> Unit) {
    val related by produceState<List<CatalogEntry>>(emptyList(), entry) {
        value = withContext(Dispatchers.IO) {
            try {
                if (entry.provider == MusicProvider.QQ) QQDiscovery.similarArtists(entry) else NeteaseDiscovery.similarArtists(entry.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
    if (related.isNotEmpty()) {
        val inset = catalogInset(wide)
        CatalogSectionHeader("相似歌手", Modifier.padding(horizontal = inset))
        LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(related, key = { it.remoteKey ?: it.id.toString() }) { CatalogCoverCard(it, Modifier.width(96.dp), open) }
        }
    }
}

@Composable
internal fun SimilarSongsDialog(track: Track, model: CodaModel, dismiss: () -> Unit) {
    var revision by remember(track.id) { mutableIntStateOf(0) }
    val state by produceState<DiscoveryState>(DiscoveryState(loading = true), track.id, revision) {
        value = DiscoveryState(loading = true)
        value = try {
            val tracks = withContext(Dispatchers.IO) { NeteaseDiscovery.similarSongs(track) }
            DiscoveryState(tracks = tracks)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DiscoveryState(error = error.localizedMessage ?: "相似歌曲加载失败")
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("相似歌曲") }, text = {
        if (state.tracks.isEmpty()) FeedStatus(state.loading, state.error != null, "暂无相似歌曲") { revision++ }
        else LazyColumn(Modifier.heightIn(max = 400.dp)) {
            itemsIndexed(state.tracks, key = { _, item -> item.id }) { index, item ->
                TrackRow(item, model, play = { model.play(state.tracks, index); dismiss() })
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } })
}

@Composable
internal fun QQRelatedSongPage(
    song: QQSongDestination, model: CodaModel, bottom: Dp, wide: Boolean, modifier: Modifier,
    back: () -> Unit, open: (CatalogEntry) -> Unit,
) {
    var revision by remember(song) { mutableIntStateOf(0) }
    val state by produceState<Result<QQRelatedSongContent>?>(null, song, revision, model.subscriptionSessionVersion) {
        value = null
        value = try {
            Result.success(withContext(Dispatchers.IO) { qqRelatedContent(song) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val content = state?.getOrNull()
    val inset = catalogInset(wide)
    BoxWithConstraints(modifier) {
        val width = maxWidth
        Column {
            CatalogBackBar(song.origin.collection?.title ?: song.origin.pageTitle ?: song.origin.tab.title, "歌曲相关内容", back)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 10.dp, bottom = bottom + 16.dp)) {
                if (content != null) {
                    if (content.favorites != null || content.labels.isNotEmpty()) item {
                        Column(Modifier.padding(horizontal = inset).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            content.favorites?.let { MutedText("收藏数 " + java.text.NumberFormat.getIntegerInstance().format(it)) }
                            if (content.labels.isNotEmpty()) Text(content.labels.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    listOf("其他版本" to content.versions, "相似歌曲" to content.similar).forEach { (title, songs) ->
                        if (songs.isNotEmpty()) {
                            item { CatalogSectionHeader(title, Modifier.padding(horizontal = inset)) }
                            itemsIndexed(songs, key = { _, track -> "$title/${track.id}" }) { index, track ->
                                Column(Modifier.padding(horizontal = inset)) { TrackRow(track, model, play = { model.play(songs, index) }) }
                            }
                        }
                    }
                    if (content.playlists.isNotEmpty()) {
                        item { CatalogSectionHeader("相关歌单", Modifier.padding(horizontal = inset)) }
                        catalogGrid(content.playlists, width, inset, open)
                    }
                }
                if (content == null || content == QQRelatedSongContent()) item {
                    FeedStatus(state == null, state?.isFailure == true, "暂无相关内容") { revision++ }
                }
            }
        }
    }
}

private suspend fun qqRelatedContent(song: QQSongDestination): QQRelatedSongContent = coroutineScope {
    val id = song.id?.takeIf { it > 0 } ?: QQPlayback.lookupSongId(song.mid) ?: throw IOException("QQ 音乐缺少歌曲编号")
    val account = QQMusic.credentials
    fun forSong() = JSONObject().put("songid", id)
    suspend fun <T> trySection(request: () -> T): T? = try {
        request()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    val versions = async {
        trySection { QQMusic.tracks(QQMusic.publicOperation("music.musichallSong.OtherVersionServer", "GetOtherVersionSongs",
            forSong()).optJSONArray("versionList")) }
    }
    val labels = async {
        trySection { QQMusic.publicOperation("music.recommend.TrackRelationServer", "GetSongLabels", forSong())
            .optJSONArray("labels").objects().mapNotNull { it.string("tagTxt") } }
    }
    val count = async {
        trySection { QQMusic.publicOperation("music.musicasset.SongFavRead", "GetSongFansNumberById",
            JSONObject().put("v_songId", org.json.JSONArray(listOf(id)))).optJSONObject("m_numbers")
            ?.string(id.toString())?.toLongOrNull() }
    }
    val similar = async {
        if (account.isEmpty()) emptyList() else trySection { QQDiscovery.similarSongs(id, account) }
    }
    val playlists = async {
        if (account.isEmpty()) emptyList() else trySection {
            QQMusic.accountOperation("music.recommend.TrackRelationServer", "GetRelatedPlaylist",
                forSong().put("vecPlaylist", org.json.JSONArray()), account).optJSONArray("vecPlaylistNew").objects()
                .flatMap { it.optJSONArray("playlists").objects() }.mapNotNull { QQLibrary.playlistEntry(it) }.distinctBy(CatalogEntry::id)
        }
    }
    val versionRows = versions.await()
    val tags = labels.await()
    val favorites = count.await()
    val songs = similar.await()
    val collections = playlists.await()
    if (QQCredential.parse(QQMusic.credentials)?.id != QQCredential.parse(account)?.id) throw CancellationException()
    if (versionRows == null && tags == null && favorites == null && songs.isNullOrEmpty() && collections.isNullOrEmpty()) {
        throw IOException("QQ 音乐歌曲相关内容加载失败")
    }
    QQRelatedSongContent(versionRows.orEmpty(), songs.orEmpty(), collections.orEmpty(), tags.orEmpty(), favorites)
}
