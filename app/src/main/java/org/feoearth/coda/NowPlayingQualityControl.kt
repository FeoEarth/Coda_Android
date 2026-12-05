// SPDX-License-Identifier: AGPL-3.0-or-later
// Badge, menu and wave mark adapted from Coda v0.1.4's NowPlayingQualityControl.
package org.feoearth.coda

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

@Composable
internal fun NowPlayingQualityControl(
    model: CodaModel, expanded: Boolean, onExpanded: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    val track = model.current ?: return
    val display = model.playbackQuality
    val origin = display.origin?.takeIf { display.trackId == track.id } ?: PlaybackOrigin(track, local = track.localUri != null)
    val source = model.playbackSources
    val output = model.playbackOutput
    val accountChange = model.subscriptionSessionVersion
    val request = remember(track, origin, output, accountChange) { source.query(track, origin, output) }
    val choices by source.qualityOptions.collectAsState()
    val switching = display.trackId == track.id && display.switching
    val badge = display.badge?.quality
    val title = badge?.label ?: "音质"
    val tint = Color.White.copy(alpha = .70f)
    LaunchedEffect(expanded, request) {
        if (expanded && !origin.local) source.loadQualities(request)
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(24.dp).testTag("nowPlayingAudioQuality")
            .clickable(enabled = enabled && !switching, role = Role.Button, onClickLabel = "选择当前歌曲音质或总是最高") { onExpanded(true) }
            .semantics {
                contentDescription = "当前音质"
                stateDescription = if (switching) "正在切换，$title" else title
            }, contentAlignment = Alignment.Center) {
            Row(Modifier.height(21.dp).clip(CircleShape)
                .background(if (expanded) Color.White.copy(alpha = .14f) else Color.Transparent)
                .border(.75.dp, Color.White.copy(alpha = .28f), CircleShape).padding(horizontal = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (switching) CircularProgressIndicator(Modifier.size(11.dp), color = Color.White, strokeWidth = 1.25.dp)
                else if (badge?.showsPlaybackWave == true) QualityWaveMark(tint)
                Text(title, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = tint,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        CodaMenu(expanded && enabled && !switching, { onExpanded(false) }, "可用音质", preferAbove = true,
            alignment = Alignment.CenterHorizontally, width = 204.dp) {
            val available = choices.available.takeIf { choices.request == request }
            val failed = choices.request == request && choices.failed
            val actual = display.served.takeIf { display.trackId == track.id }
            val options = PlayerQuality.menuOptions(available.orEmpty(), actual)
            Column(Modifier.selectableGroup()) {
                options.forEach { option ->
                    CodaMenuItem(PlayerQuality.label(option),
                        selected = !model.alwaysHighestQuality &&
                            option.quality.preferenceGroup == (actual?.quality ?: model.audioQuality).preferenceGroup,
                        enabled = !origin.local) {
                        onExpanded(false)
                        model.changeAudioQuality(option.quality.preferenceGroup)
                    }
                }
                when {
                    available == null && !origin.local -> QualityMenuStatus("正在获取音质…")
                    failed -> CodaMenuItem("重新获取音质列表") { source.loadQualities(request, reload = true) }
                    options.isEmpty() -> QualityMenuStatus("当前音源暂无可切换音质")
                }
                CodaMenuDivider()
                CodaMenuItem("总是最高", selected = model.alwaysHighestQuality) {
                    onExpanded(false)
                    model.changeAlwaysHighestQuality()
                }
            }
        }
    }
}

@Composable
private fun QualityMenuStatus(message: String) {
    Text(message, Modifier.padding(horizontal = 12.dp, vertical = 10.dp), fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun QualityWaveMark(tint: Color) {
    Spacer(Modifier.size(15.dp, 11.dp).drawWithCache {
        val path = Path().apply {
            for (wave in 0..2) {
                val offset = wave * size.width * .14f
                for (step in 0..32) {
                    val t = step / 32f
                    val x = offset + size.width * .72f * t
                    val y = size.height * (.5f - sin(t * 2 * PI).toFloat() * .38f)
                    if (step == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
        }
        val stroke = Stroke(.85.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDrawBehind { drawPath(path, tint, style = stroke) }
    })
}
