package org.feoearth.coda

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp

internal enum class SettingsRowKind { Plain, Page, Link }

internal val LocalSettingsCardColor = staticCompositionLocalOf { Color.White }

@Composable
internal fun settingsBackground(wide: Boolean): Color = when {
    wide -> MaterialTheme.colorScheme.background
    isSystemInDarkTheme() -> Color.Black
    else -> Color(0xFFF2F2F7)
}

@Composable
internal fun settingsCardColor(wide: Boolean): Color = when {
    isSystemInDarkTheme() -> Color(0xFF1C1C1E)
    wide -> Color(0xFFF2F2F7)
    else -> Color.White
}

@Composable
internal fun SettingsSection(
    title: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 16.dp).semantics { heading() },
            fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(16.dp), color = LocalSettingsCardColor.current,
            contentColor = colors.onSurface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
        if (footer != null) Text(footer, Modifier.padding(horizontal = 16.dp),
            fontSize = 13.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun SettingsLine(
    title: String, value: String? = null, icon: ImageVector? = null, subtitle: String? = null,
    enabled: Boolean = true, accent: Boolean = false, kind: SettingsRowKind = SettingsRowKind.Plain,
    trailing: @Composable (() -> Unit)? = null, action: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val text = if (accent) colors.primary else colors.onSurface
    val foreground = if (enabled) text else text.copy(alpha = .38f)
    val click = if (action == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = action)
    Row(Modifier.fillMaxWidth().then(click).heightIn(min = 46.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        if (icon != null) Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(19.dp), tint = foreground)
        }
        SettingsLabel(title, subtitle, foreground, Modifier.weight(1f))
        if (value != null) Text(value, Modifier.widthIn(max = 126.dp), fontSize = 14.sp, lineHeight = 18.sp,
            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
        when (kind) {
            SettingsRowKind.Page -> Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(17.dp),
                tint = colors.onSurfaceVariant.copy(alpha = .64f))
            SettingsRowKind.Link -> Icon(SettingsIcons.ExternalLink, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            SettingsRowKind.Plain -> Unit
        }
        trailing?.invoke()
    }
}

@Composable
internal fun SettingsToggle(
    title: String, checked: Boolean, change: (Boolean) -> Unit, subtitle: String? = null,
    icon: ImageVector? = null, enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val foreground = colors.onSurface.copy(alpha = if (enabled) 1f else .38f)
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (icon != null) Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(19.dp), tint = foreground)
        }
        SettingsLabel(title, subtitle, foreground, Modifier.weight(1f))
        SettingsSwitch(checked, enabled)
    }
}

@Composable
private fun SettingsLabel(title: String, subtitle: String?, foreground: Color, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, fontSize = 16.sp, lineHeight = 21.sp, color = foreground)
        if (subtitle != null) Text(subtitle, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SettingsSwitch(checked: Boolean, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val position = animateFloatAsState(if (checked) 1f else 0f, tween(180), label = "Settings switch thumb")
    val track = animateColorAsState(if (checked) CodaRed else colors.onSurface.copy(alpha = .16f), tween(180),
        label = "Settings switch track")
    Canvas(Modifier.size(48.dp, 29.dp)) {
        val radius = size.height / 2f
        val progress = if (layoutDirection == LayoutDirection.Ltr) position.value else 1f - position.value
        val x = lerp(radius, size.width - radius, progress)
        drawRoundRect(track.value.copy(alpha = track.value.alpha * (if (enabled) 1f else .47f)), cornerRadius = CornerRadius(radius))
        drawCircle(Color.Black.copy(alpha = .10f), radius - 1.5.dp.toPx(), Offset(x, radius + .6.dp.toPx()))
        drawCircle(Color.White.copy(alpha = if (enabled) 1f else .65f), radius - 2.dp.toPx(), Offset(x, radius))
    }
}

@Composable
internal fun SettingsDivider(withIcon: Boolean = false) {
    HorizontalDivider(Modifier.padding(start = if (withIcon) 49.dp else 16.dp), thickness = Dp.Hairline,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
}

internal object SettingsIcons {
    val Document = icon("Document", "M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9Z M14 3v6h6 M8 13h8 M8 17h8")
    val FileAdd = icon("Add file", "M14 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9Z M14 3v6h6 M12 11v6 M9 14h6")
    val LinkAdd = icon("Add link", "M9 15l-1.4 1.4a3 3 0 0 1-4.2-4.2l4-4a3 3 0 0 1 4.2 0 M11 9l4-4a3 3 0 0 1 4.2 4.2l-1.3 1.3 M8 13l5-5 M17 14v7 M13.5 17.5h7")
    val Link = icon("Link", "M10 13l4-4 M9 16l-2 2a3 3 0 0 1-4.2-4.2l4-4a3 3 0 0 1 4 0 M15 8l2-2a3 3 0 0 1 4.2 4.2l-4 4a3 3 0 0 1-4 0")
    val ExternalLink = icon("Open link", "M6 18 18 6 M7 6h11v11")
    val Storage = icon("Storage", "M5 9l2-5h10l2 5 M5 9h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2Z M7 15h.01 M11 15h.01")
    val Code = icon("Repository", "M8 6l-6 6 6 6 M16 6l6 6-6 6 M14 4l-4 16")
    val Import = icon("Import", "M12 3v11 M8 10l4 4 4-4 M5 12v7a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-7")
    val Refresh = icon("Refresh", "M20 8a8 8 0 0 0-14-3L3 8 M3 3v5h5 M4 16a8 8 0 0 0 14 3l3-3 M16 16h5v5")
    val Remove = icon("Remove", "M3 6h18 M5 6l1 13a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2l1-13 M9 6V3h6v3 M10 10v7 M14 10v7")
    val Version = icon("Version", "M10 3 8 21 M16 3l-2 18 M4 9h16 M3 15h16")
    val Build = icon("Build", "M5 21l-2-2 10-10 2 2Z M11 7l5 5 3-3-5-5H9Z M18 9l3 3")
    val Person = icon("Developer", "M16 8a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z M4 21v-2a4 4 0 0 1 4-4h8a4 4 0 0 1 4 4v2")
    val Web = icon("Website", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z M3 12h18 M12 3a14 14 0 0 1 0 18 14 14 0 0 1 0-18Z")
    val Box = icon("Release", "M12 3 3 8v8l9 5 9-5V8Z M3 8l9 5 9-5 M12 13v8 M7.5 5.5l9 5")
    val Image = icon("Cover", "M4 4h16a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1Z M3 16l5-5 4 4 3-3 6 6 M16 8h.01")

    private fun icon(name: String, path: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        addPath(PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()
}
