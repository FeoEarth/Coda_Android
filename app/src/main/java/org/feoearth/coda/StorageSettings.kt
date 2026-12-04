package org.feoearth.coda

import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.storage.StorageManager
import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class StorageCapacity(val total: Long, val available: Long) {
    val used: Long = total.coerceAtLeast(0) - available.coerceIn(0, total.coerceAtLeast(0))

    fun fractions(appBytes: Long): List<Float> {
        if (total <= 0) return listOf(0f, 0f, 1f)
        val app = appBytes.coerceIn(0, used)
        return listOf(app, used - app, total - used).map { (it.toDouble() / total).toFloat() }
    }
}

private data class StorageUsage(
    val downloads: Long, val images: Long, val audio: Long, val otherCache: Long, val capacity: StorageCapacity,
    val packageBytes: Long?,
    val officialAudio: Long,
) {
    val appBytes: Long get() = packageBytes ?: (downloads + images + audio + officialAudio + otherCache)
}

private fun storageUsage(context: Context): StorageUsage {
    fun File.bytes() = walkTopDown().filter(File::isFile).sumOf(File::length)
    val images = context.imageLoader.diskCache?.size ?: 0
    val audio = File(context.cacheDir, "qishui-audio").bytes()
    val officialAudio = File(context.cacheDir, "official-audio").bytes()
    return StorageUsage(
        downloads = File(context.filesDir, "offline").bytes(),
        images = images,
        audio = audio,
        otherCache = (context.cacheDir.bytes() - images - audio - officialAudio).coerceAtLeast(0),
        capacity = StorageCapacity(context.filesDir.totalSpace, context.filesDir.usableSpace),
        packageBytes = packageStorageBytes(context),
        officialAudio = officialAudio,
    )
}

private fun packageStorageBytes(context: Context): Long? = try {
    val volume = context.getSystemService(StorageManager::class.java).getUuidForPath(context.filesDir)
    val stats = context.getSystemService(StorageStatsManager::class.java)
        .queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
    (stats.appBytes + stats.dataBytes).takeIf { it > 0 }
} catch (_: IOException) {
    null
} catch (_: PackageManager.NameNotFoundException) {
    null
} catch (_: SecurityException) {
    null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorageSettingsSection(openDownloads: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<StorageUsage?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var cacheError by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmAudioClear by remember { mutableStateOf(false) }
    var showLimits by remember { mutableStateOf(false) }
    val preferences = remember(context) { Library(context).preferences }
    var limit by remember(context) {
        mutableStateOf(if (preferences.getBoolean("automatic-audio-cache", true)) 0 else preferences.getInt("audio-cache-megabytes", 5000))
    }
    LaunchedEffect(context) { usage = withContext(Dispatchers.IO) { storageUsage(context) } }
    fun size(bytes: Long?): String = bytes?.let { Formatter.formatShortFileSize(context, it) } ?: "—"

    SettingsSection("存储空间", footer = "清除的封面会在需要时重新获取。") {
        val snapshot = usage
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (snapshot == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("正在计算存储空间…", color = colors.onSurfaceVariant, fontSize = 13.sp)
                }
            } else if (snapshot.capacity.total > 0) {
                val caption = "已用 ${size(snapshot.capacity.used)}，共 ${size(snapshot.capacity.total)}"
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("本机存储", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp))
                    Text(caption, color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterVertically))
                }
                StorageCapacityBar(snapshot.capacity.fractions(snapshot.appBytes), caption)
            } else {
                Text("暂时无法读取设备容量", color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        SettingsDivider()
        SettingsLine(if (snapshot?.packageBytes == null) "已统计的 Coda 占用" else "Coda 占用",
            size(snapshot?.appBytes), icon = SettingsIcons.Storage)
        SettingsDivider(withIcon = true)
        SettingsLine("已下载", size(snapshot?.downloads), icon = PlayerIcons.Downloads,
            kind = SettingsRowKind.Page, action = openDownloads)
        SettingsDivider(withIcon = true)
        SettingsLine("封面缓存", size(snapshot?.images), icon = SettingsIcons.Image, trailing = {
            if (clearing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else TextButton(onClick = { confirmClear = true }, enabled = (snapshot?.images ?: 0) > 0,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text("删除", fontSize = 14.sp)
            }
        })
        if ((snapshot?.audio ?: 0) > 0) {
            SettingsDivider(withIcon = true)
            SettingsLine("汽水音乐歌曲缓存", size(snapshot?.audio), icon = PlayerIcons.Note)
        }
        SettingsDivider(withIcon = true)
        SettingsLine("歌曲缓存", size(snapshot?.officialAudio), icon = PlayerIcons.Note, trailing = {
            TextButton(onClick = { confirmAudioClear = true }, enabled = (snapshot?.officialAudio ?: 0) > 0 && !clearing) { Text("删除") }
        })
        SettingsDivider()
        Box {
            SettingsLine("歌曲缓存上限", if (limit == 0) "自动" else size(limit.toLong() * 1_000_000), action = { showLimits = true })
            CodaMenu(showLimits, { showLimits = false }, "歌曲缓存上限") {
                val choices = (listOf(0, 500, 1000, 2000, 5000, 10_000) + limit).distinct().sorted()
                choices.forEach { value ->
                    CodaMenuItem(if (value == 0) "自动" else size(value.toLong() * 1_000_000),
                        selected = value == limit) {
                        limit = value
                        showLimits = false
                        preferences.edit().putBoolean("automatic-audio-cache", value == 0).apply {
                            if (value > 0) putInt("audio-cache-megabytes", value)
                        }.apply()
                    }
                }
            }
        }
        SettingsDivider(withIcon = true)
        SettingsLine("其他临时缓存", size(snapshot?.otherCache), icon = PlayerIcons.Folder)
        if (cacheError) Text("清理封面缓存失败", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
    }
    if (confirmAudioClear) AlertDialog(
        onDismissRequest = { confirmAudioClear = false }, title = { Text("清除歌曲缓存？") },
        confirmButton = { TextButton(onClick = {
            confirmAudioClear = false
            clearing = true
            scope.launch {
                withContext(Dispatchers.IO) { StreamingAudioCache.obtain(context).clear() }
                usage = withContext(Dispatchers.IO) { storageUsage(context) }
                clearing = false
            }
        }) { Text("清除") } },
        dismissButton = { TextButton(onClick = { confirmAudioClear = false }) { Text("取消") } },
    )
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("清除封面缓存？") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                clearing = true
                cacheError = false
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        val loader = context.imageLoader
                        try {
                            loader.memoryCache?.clear()
                            loader.diskCache?.clear()
                            true
                        } catch (_: IOException) {
                            false
                        }
                    }
                    cacheError = !outcome
                    usage = withContext(Dispatchers.IO) { storageUsage(context) }
                    clearing = false
                }
            }) { Text("清除") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageCapacityBar(fractions: List<Float>, caption: String) {
    val colors = MaterialTheme.colorScheme
    val barColors = listOf(CodaRed, colors.onSurface.copy(alpha = .36f), colors.onSurface.copy(alpha = .06f))
    val background = LocalSettingsCardColor.current
    val shape = RoundedCornerShape(4.dp)
    Canvas(Modifier.fillMaxWidth().height(18.dp).clip(shape)
        .border(.5.dp, colors.onSurface.copy(alpha = .08f), shape)
        .semantics { contentDescription = "设备存储占用，$caption" }) {
        var x = 0f
        fractions.forEachIndexed { index, fraction ->
            val width = (fraction * size.width).coerceAtMost(size.width - x)
            if (width > 0f) {
                drawRect(barColors[index], topLeft = Offset(x, 0f), size = Size(width, size.height))
                x += width
                if (x < size.width && index < fractions.lastIndex) {
                    val gap = minOf(.8.dp.toPx(), width / 2)
                    drawRect(background, topLeft = Offset(x - gap, 0f), size = Size(gap, size.height))
                }
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        StorageLegend("Coda", barColors[0])
        StorageLegend("其他已用", barColors[1])
        StorageLegend("可用", colors.onSurface.copy(alpha = .14f))
    }
}

@Composable
private fun StorageLegend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp)
    }
}
