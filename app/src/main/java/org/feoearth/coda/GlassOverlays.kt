package org.feoearth.coda

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch

internal val LocalCodaToasts = staticCompositionLocalOf<SnackbarHostState?> { null }

@Composable
internal fun rememberCodaToast(): (String) -> Unit {
    val host = LocalCodaToasts.current
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    return remember(host, context, scope) {
        { message ->
            if (host == null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            else scope.launch { host.showSnackbar(message, duration = SnackbarDuration.Short) }
        }
    }
}

@Composable
internal fun GlassToastHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier.padding(horizontal = 16.dp).widthIn(max = 460.dp)) { data ->
        CompatibleGlassSurface(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, ContinuousGlassShape(10.dp),
            GlassRole.Toast, live = true, blocksTouches = data.visuals.actionLabel != null) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(data.visuals.message, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium)
                data.visuals.actionLabel?.let { label -> TextButton(onClick = data::performAction) { Text(label) } }
            }
        }
    }
}

@Composable
internal fun GlassPlaylistWindow(
    title: String, dismiss: () -> Unit, actions: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = dismiss) {
        GlassDialogMetrics()
        CompatibleGlassSurface(Modifier.widthIn(max = 460.dp).fillMaxWidth().semantics { paneTitle = title },
            ContinuousGlassShape(26.dp), GlassRole.Panel, live = true, blocksTouches = true) {
            Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)
                    CompatibleGlassSurface(interactive = true) {
                        IconButton(onClick = dismiss) { Icon(Icons.Default.Close, "关闭$title") }
                    }
                }
                content()
                if (actions != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    content = actions)
            }
        }
    }
}
