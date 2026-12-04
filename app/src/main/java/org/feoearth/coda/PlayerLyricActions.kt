// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

@Composable
internal fun ManualLyricsDialog(model: CodaModel, track: Track, close: () -> Unit) {
    var source by remember(track.id) { mutableStateOf(LyricSource.QQ) }
    var query by rememberSaveable(track.id) {
        mutableStateOf(LyricMatching.keywords(track).firstOrNull().orEmpty())
    }
    var submitted by remember(track.id) { mutableStateOf(query to 0) }
    var results by remember { mutableStateOf<List<LyricHit>>(emptyList()) }
    var error by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(true) }
    var providers by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val store = model.lyricsStore
    val search = {
        focus.clearFocus()
        if (query.isNotBlank()) submitted = query.trim() to (submitted.second + 1)
    }
    LaunchedEffect(track.id, source, submitted) {
        results = emptyList()
        error = false
        searching = true
        try {
            val matches = withTimeoutOrNull(15_000) { store.search(track, source, submitted.first) }
            results = matches.orEmpty()
            error = matches == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        } finally {
            searching = false
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("手动匹配歌词") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchField(query, { query = it.take(220) }, "歌曲名和歌手", search)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Box {
                    TextButton(onClick = { providers = true }) { Text(source.label) }
                    CodaMenu(providers, { providers = false }, "歌词来源") {
                        for (provider in LyricSource.online) {
                            CodaMenuItem(provider.label, selected = source == provider) {
                                source = provider
                                providers = false
                                search()
                            }
                        }
                    }
                }
                TextButton(onClick = search, enabled = query.isNotBlank()) { Text("搜索") }
            }
            when {
                searching -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).size(22.dp))
                error -> Text("搜索失败，请重试")
                results.isEmpty() -> Text("未找到歌曲")
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(results, key = { it.recording.id }) { hit ->
                        val found = hit.recording
                        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) {
                            store.select(track, hit.source, found)
                            close()
                        }.heightIn(min = 55.dp).padding(vertical = 7.dp)) {
                            Text(found.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val details = listOfNotNull(found.artist.takeIf(String::isNotBlank), found.album.takeIf(String::isNotBlank),
                                found.duration.takeIf { it > 0 }?.let { String.format(Locale.ROOT, "%d:%02d", it / 60_000, it / 1_000 % 60) })
                            Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
}
