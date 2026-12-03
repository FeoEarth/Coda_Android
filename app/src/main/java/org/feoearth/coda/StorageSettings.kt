package org.feoearth.coda

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class StorageUsage(val downloads: Long, val images: Long, val otherCache: Long, val available: Long, val capacity: Long) {
    val appBytes: Long get() = downloads + images + otherCache
}

private fun storageUsage(context: Context): StorageUsage {
    fun File.bytes() = walkTopDown().filter(File::isFile).sumOf(File::length)
    val disk = context.imageLoader.diskCache
    val images = disk?.size ?: 0
    return StorageUsage(
        File(context.filesDir, "offline").bytes(),
        images,
        (context.cacheDir.bytes() - images).coerceAtLeast(0),
        context.filesDir.usableSpace,
        context.filesDir.totalSpace,
    )
}

@Composable
internal fun StorageSettingsSection(openDownloads: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<StorageUsage?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var cacheError by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(context) { usage = withContext(Dispatchers.IO) { storageUsage(context) } }
    fun size(bytes: Long?): String = bytes?.let { Formatter.formatShortFileSize(context, it) } ?: "—"
    SettingsSection("存储空间") {
        val snapshot = usage
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (snapshot == null) {
                Text("正在计算存储空间…", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (snapshot.capacity > 0) {
                val used = (snapshot.capacity - snapshot.available).coerceIn(0, snapshot.capacity)
                Text("已使用 ${size(used)} / ${size(snapshot.capacity)}", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(
                    progress = { (used.toDouble() / snapshot.capacity).toFloat() }, modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text("暂时无法读取设备容量", style = MaterialTheme.typography.bodySmall)
            }
        }
        SettingsDivider()
        SettingsLine("已统计的 Coda 占用", size(snapshot?.appBytes))
        SettingsDivider()
        SettingsLine("已下载", size(snapshot?.downloads), action = openDownloads)
        SettingsDivider()
        SettingsLine("封面缓存", size(snapshot?.images))
        SettingsDivider()
        SettingsLine("其他临时缓存", size(snapshot?.otherCache))
        SettingsDivider()
        SettingsLine("清除封面缓存", enabled = !clearing && (snapshot?.images ?: 0) > 0, action = { confirmClear = true })
        if (cacheError) Text("清理封面缓存失败", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.error)
    }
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
                        } catch (_: java.io.IOException) {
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
