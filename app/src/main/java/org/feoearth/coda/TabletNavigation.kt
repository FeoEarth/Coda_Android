package org.feoearth.coda

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun TabletNavigation(
    selected: PhoneTab, provider: MusicProvider, settingsSelected: Boolean,
    onTab: (PhoneTab) -> Unit, onProvider: (MusicProvider) -> Unit,
    onAccount: () -> Unit, onSettings: () -> Unit, bottom: Dp,
) {
    Column(Modifier.width(214.dp).fillMaxHeight()
        .background(MaterialTheme.colorScheme.surfaceContainerLow)
        .statusBarsPadding().imePadding().padding(bottom = bottom)
        .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
        PhoneTab.entries.forEach { tab ->
            NavigationDrawerItem(
                label = { Text(tab.title) }, selected = !settingsSelected && selected == tab, onClick = { onTab(tab) },
                icon = {
                    val icon = when (tab) {
                        PhoneTab.Home -> Icons.Default.Home
                        PhoneTab.Explore -> Icons.Default.Search
                        PhoneTab.Library -> Icons.Default.Person
                    }
                    Icon(icon, null)
                },
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        MusicProvider.entries.forEach { source ->
            NavigationDrawerItem(label = { Text(source.label) }, selected = provider == source,
                onClick = { onProvider(source) }, modifier = Modifier.heightIn(min = 44.dp))
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        NavigationDrawerItem(label = { Text("账号") }, icon = { Icon(Icons.Default.AccountCircle, null) },
            selected = false, onClick = onAccount)
        NavigationDrawerItem(label = { Text("设置") }, icon = { Icon(Icons.Default.Settings, null) },
            selected = settingsSelected, onClick = onSettings)
    }
}
