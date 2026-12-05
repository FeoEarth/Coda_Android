package org.feoearth.coda

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

private val MusicProvider.searchLabel: String
    get() = when (this) {
        MusicProvider.Netease -> "网易云"
        MusicProvider.QQ -> "QQ"
        MusicProvider.Kugou -> "酷狗"
        MusicProvider.Qishui -> "汽水"
        MusicProvider.Bodian -> "波点"
    }

@Composable
internal fun SearchScopePicker(
    providers: List<MusicProvider>, selected: MusicProvider?, modifier: Modifier, select: (MusicProvider?) -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f))
        .padding(2.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (provider in listOf(null) + providers) {
            val active = selected == provider
            Box(Modifier.weight(1f).heightIn(min = 36.dp).clip(RoundedCornerShape(6.dp))
                .then(if (active) Modifier.background(MaterialTheme.colorScheme.surface) else Modifier)
                .selectable(active, role = Role.Tab) { select(provider) }, contentAlignment = Alignment.Center) {
                Text(provider?.searchLabel ?: "综合", fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun SearchCollectionCard(
    entry: CatalogEntry, modifier: Modifier, search: AggregateSearch, result: CatalogSearchResult, aggregate: Boolean,
    open: (CatalogEntry) -> Unit,
) {
    var versions by remember(entry.searchKey()) { mutableStateOf(false) }
    val supported = entry.kind == CatalogKind.Albums || entry.kind == CatalogKind.Artists
    val badge: (@Composable () -> Unit)? = if (aggregate && entry.kind == CatalogKind.Playlists) {
        { Text(entry.provider.searchLabel, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(6.dp).background(MaterialTheme.colorScheme.surface,
                RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 2.dp), fontSize = 10.sp) }
    } else null
    CatalogCoverCard(entry, modifier, open, subtitle = entry.subtitle.takeIf { entry.kind == CatalogKind.Albums },
        versions = badge, showVersions = if (supported) ({ versions = true }) else null)
    if (versions) SearchVersionsDialog(
        if (entry.kind == CatalogKind.Albums) "专辑版本" else "歌手版本",
        result.collectionVersions[entry.searchKey()].orEmpty().ifEmpty { listOf(entry) },
        { search.versions(entry) }, CatalogEntry::provider, open,
    ) { versions = false }
}

@Composable
internal fun <T> SearchVersionsDialog(
    title: String, initial: List<T>, fetch: suspend () -> List<T>,
    source: (T) -> MusicProvider?, select: (T) -> Unit, autoLoad: Boolean = false, dismiss: () -> Unit,
) {
    var fetched by remember { mutableStateOf<List<T>>(emptyList()) }
    var error by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(if (autoLoad) 1 else 0) }
    LaunchedEffect(attempt) {
        if (attempt == 0) return@LaunchedEffect
        pending = true
        error = false
        try {
            fetched = fetch()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        } finally {
            pending = false
        }
    }
    GlassPlaylistWindow(title, dismiss = dismiss) {
        Column {
            for (item in (initial + fetched).distinctBy(source)) {
                val provider = source(item) ?: continue
                TextButton(onClick = { dismiss(); select(item) }, modifier = Modifier.fillMaxWidth()) {
                    Text("在${provider.label}中打开")
                }
            }
            if (pending) FeedStatus(true, false, "") {}
            else if (error) FeedStatus(false, true, "") { attempt++ }
            else if (attempt > 0 && fetched.isEmpty()) Text("未找到其他平台版本")
            else TextButton(onClick = { attempt++ }) { Text("查找其他平台版本") }
        }
    }
}
