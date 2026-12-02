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

private data class StorageUsage(val downloads: Long, val images: Long, val otherCache: Long, val available: Long)

private fun storageUsage(context: Context): StorageUsage {
    fun File.bytes() = walkTopDown().filter(File::isFile).sumOf(File::length)
    val disk = context.imageLoader.diskCache
    val images = disk?.size ?: 0
    return StorageUsage(
        File(context.filesDir, "offline").bytes(),
        images,
        (context.cacheDir.bytes() - images).coerceAtLeast(0),
        context.filesDir.usableSpace,
    )
}

@Composable
internal fun StorageSettings(dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<StorageUsage?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var cacheError by remember { mutableStateOf(false) }
    LaunchedEffect(context) { usage = withContext(Dispatchers.IO) { storageUsage(context) } }
    AlertDialog(
        onDismissRequest = dismiss, title = { Text("存储空间") },
        text = {
            val snapshot = usage
            if (snapshot == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val rows = listOf("离线下载" to snapshot.downloads, "封面缓存" to snapshot.images,
                    "其他临时缓存" to snapshot.otherCache, "设备可用空间" to snapshot.available)
                rows.forEach { (label, bytes) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label)
                        Text(Formatter.formatShortFileSize(context, bytes))
                    }
                }
                if (cacheError) Text("清理封面缓存失败", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(enabled = !clearing && (usage?.images ?: 0) > 0, onClick = {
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
            }) { Text("清除封面缓存") }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("完成") } },
    )
}
