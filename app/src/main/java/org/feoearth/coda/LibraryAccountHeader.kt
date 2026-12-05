package org.feoearth.coda

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs

internal fun libraryAvatarDepth(index: Int, current: Int, count: Int): Int = Math.floorMod(index - current, count)
internal fun libraryAvatarAlpha(depth: Int): Float = when (depth) { 0 -> 1f; 1, 2 -> .75f - depth * .15f; else -> 0f }

@Composable
internal fun LibraryAccountHeader(model: CodaModel, inset: Dp, onLogin: () -> Unit,
    onCloud: () -> Unit, onRecents: () -> Unit, onDownloads: () -> Unit, more: @Composable (Dp) -> Unit) {
    val accounts = model.musicAccounts.enabledAccounts
    var shown by rememberSaveable { mutableStateOf<MusicProvider?>(null) }
    val index = accounts.indexOfFirst { it.provider == shown }.coerceAtLeast(0)
    val current = accounts.getOrNull(index)
    val platform = current?.provider ?: model.pageProvider
    val reduced = rememberPlayerReduceMotion()
    val animation = if (reduced) snap() else spring<Float>(.82f, 273f)
    val background = MaterialTheme.colorScheme.background
    val advance by rememberUpdatedState<(Int) -> Unit>({ amount ->
        if (accounts.size > 1) shown = accounts[Math.floorMod(index + amount, accounts.size)].provider
    })
    val backCount = (accounts.size - 1).coerceIn(0, 2)
    val hasCloud = accounts.any { MusicPlatformCapabilities.supports(it.provider, PlatformCapability.Cloud) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = inset)) {
        val step = if (maxWidth >= 345.dp) 14.dp else 9.dp
        val side = (maxWidth - 169.dp - step * backCount - 12.dp).coerceIn(62.dp, 100.dp)
        val rightWidth = maxWidth - side - step * backCount - 12.dp
        val circle = ((rightWidth - 12.dp) / 4).coerceIn(32.dp, 48.dp)
        Row(Modifier.height(maxOf(100.dp, side)), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(side + step * backCount).height(side)
                .clickable(enabled = accounts.size > 1, onClickLabel = "显示下一个账号") { advance(1) }
                .pointerInput(accounts.size) {
                    if (accounts.size > 1) {
                        var distance = 0f
                        detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                            if (abs(distance) >= 12.dp.toPx()) advance(if (distance < 0f) 1 else -1)
                        }) { change, delta -> change.consume(); distance += delta }
                    }
                }.semantics {
                    contentDescription = current?.let { "${it.nickname}，${it.provider.label}" } ?: "未登录"
                    if (accounts.size > 1) customActions = listOf(
                        CustomAccessibilityAction("下一个账号") { advance(1); true },
                        CustomAccessibilityAction("上一个账号") { advance(-1); true },
                    )
                }) {
                if (accounts.isEmpty()) AvatarPlaceholder(Modifier.size(side))
                for ((offset, item) in accounts.withIndex()) key(item.provider, item.id) {
                    val depth = libraryAvatarDepth(offset, index, accounts.size)
                    val scale by animateFloatAsState(1f - depth.coerceAtMost(2) * .12f, animation, label = "Avatar scale")
                    val x by animateFloatAsState(step.value * depth.coerceAtMost(2), animation, label = "Avatar position")
                    val alpha by animateFloatAsState(libraryAvatarAlpha(depth), animation, label = "Avatar opacity")
                    Artwork(
                        Track("library-account:${item.provider}:${item.id}", item.nickname, "",
                            artwork = model.profileAvatar(item.provider) ?: item.avatar),
                        Modifier.size(side).zIndex((accounts.size - depth).toFloat()).graphicsLayer {
                            translationX = x.dp.toPx()
                            transformOrigin = TransformOrigin(1f, .5f)
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                        }.then(if (depth == 0) Modifier else Modifier.border(2.dp, background, CircleShape)),
                        pixels = 192, circular = true,
                    ) { AvatarPlaceholder(Modifier.fillMaxSize()) }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(PlatformMarks[platform], null, Modifier.size(16.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(platform.label, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (current == null) Text("登录${platform.label}",
                    Modifier.clickable(role = Role.Button, onClick = onLogin),
                    color = CodaRed, fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                else Crossfade(current, animationSpec = if (reduced) snap() else spring(.82f, 273f), label = "Library account") {
                    Text(model.profileNickname(it.provider) ?: it.nickname, fontWeight = FontWeight.Bold, fontSize = 22.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    LibraryShortcut(PlayerIcons.Cloud, "云盘", circle, hasCloud, action = onCloud)
                    LibraryShortcut(PlayerIcons.Clock, "最近播放", circle, action = onRecents)
                    LibraryShortcut(CodaNavigationIcons.Download, "下载", circle, action = onDownloads)
                    more(circle)
                }
            }
        }
    }
}

@Composable
private fun AvatarPlaceholder(modifier: Modifier) {
    Box(modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Person, null, Modifier.fillMaxSize(.4f), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun LibraryShortcut(icon: ImageVector, label: String, side: Dp, enabled: Boolean = true,
    interactive: Boolean = false, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressing by interaction.collectIsPressedAsState()
    val reduced = rememberPlayerReduceMotion()
    val scale by animateFloatAsState(if (pressing && !interactive && !reduced) .95f else 1f,
        if (reduced) snap() else spring(.76f, 420f), label = "Library shortcut press")
    // These controls are inside the scene recorded for the dock. Sample the
    // page tone as inline glass so the recording cannot draw itself.
    CompatibleGlassSurface(modifier = Modifier.size(side).graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = if (enabled) 1f else .4f
    }, interactive = interactive) {
        Box(Modifier.matchParentSize().clip(CircleShape).clickable(interactionSource = interaction,
            indication = null, enabled = enabled, onClickLabel = label, role = Role.Button, onClick = action),
            contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(minOf(20.dp, side * .48f)), MaterialTheme.colorScheme.onSurface)
        }
    }
}
