package org.feoearth.coda

import android.animation.ValueAnimator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

@Composable
internal fun LyricsPanel(
    model: CodaModel, track: Track?, state: LazyListState, tablet: Boolean, controls: LyricControlsInsets,
) {
    val lines = model.lyrics
    if (lines.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(bottom = controls.visible)) {
            CenterMessage {
                when {
                    model.loadingLyrics -> CircularProgressIndicator(Modifier.size(28.dp))
                    model.lyricsError != null -> {
                        Text(model.lyricsError.orEmpty())
                        TextButton(onClick = { model.loadLyrics(track, retry = true) }) { Text("重试") }
                    }
                    else -> Text("暂无同步歌词", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        model.lyricsError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val active by remember(model, lines) {
            derivedStateOf { Lyrics.activeIndex(lines, model.position + model.lyricOffset) }
        }
        var browsing by remember(track?.id) { mutableStateOf(false) }
        var seekTarget by remember(track?.id, lines) { mutableStateOf<Int?>(null) }
        LaunchedEffect(seekTarget) {
            val target = seekTarget ?: return@LaunchedEffect
            // Keep following the tapped row while Media3 reports the new position.
            withTimeoutOrNull(600) { snapshotFlow { active }.first { it == target } }
            seekTarget = null
        }
        val scrollInput = remember(track?.id) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput && available.y != 0f) browsing = true
                    return Offset.Zero
                }
            }
        }
        LaunchedEffect(state, browsing) {
            if (!browsing) return@LaunchedEffect
            snapshotFlow { state.isScrollInProgress }.collectLatest { scrolling ->
                if (!scrolling) {
                    delay(3_000)
                    browsing = false
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val padding = lyricViewportPadding(maxHeight, controls)
            val focus = padding.calculateTopPadding()
            val target = (seekTarget ?: active).coerceIn(lines.indices)
            var positioned by remember(track?.id, lines, maxWidth, focus) { mutableStateOf(false) }
            LaunchedEffect(target, lines, browsing, maxWidth, focus) {
                if (browsing) return@LaunchedEffect
                if (!positioned || !ValueAnimator.areAnimatorsEnabled()) {
                    state.scrollToItem(target)
                    positioned = true
                } else if (state.firstVisibleItemIndex != target || state.firstVisibleItemScrollOffset != 0) {
                    state.animateScrollToItem(target)
                }
            }
            val fontSize = if (tablet) (36f + (maxWidth.value - 600f) * .035f).roundToInt().coerceIn(36, 48) else 28
            val rowSpacing = if (tablet) (25f * fontSize / 36f).dp else 0.dp
            val edges = if (tablet) Modifier.lyricEdgeFade() else Modifier
            LazyColumn(Modifier.fillMaxSize().padding(bottom = controls.visible.coerceIn(0.dp, maxHeight))
                .then(edges).nestedScroll(scrollInput),
                state = state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(rowSpacing),
            ) {
                itemsIndexed(lines, key = { index, line -> "$index/${line.time}" }) { index, line ->
                    LyricRow(model, line, index == active, browsing, tablet, fontSize) {
                        seekTarget = index
                        browsing = false
                        model.seek((line.time - model.lyricOffset).coerceAtLeast(0L))
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricRow(
    model: CodaModel, line: LyricLine, active: Boolean, browsing: Boolean, tablet: Boolean, fontSize: Int, seek: () -> Unit,
) {
    val inactive = Color.White.copy(alpha = if (tablet && browsing) .72f else .38f)
    val textColor = if (active) Color.White else inactive
    val annotation = if (tablet && active) Color.White.copy(alpha = .76f) else textColor
    val lineHeight = if (tablet) (fontSize * 1.22f).sp else 35.sp
    Column(Modifier.fillMaxWidth().semantics { selected = active }
        .clickable(role = Role.Button, onClickLabel = "跳转到这句歌词", onClick = seek)
        .padding(vertical = if (tablet) 0.dp else 9.dp)) {
        val romanization = line.romanization?.takeIf { model.showRomanization }
        if (tablet && romanization != null) {
            Text(romanization, Modifier.padding(bottom = 5.dp), fontSize = 16.sp,
                fontWeight = FontWeight.Bold, color = annotation)
        }
        if (active && line.syllables.isNotEmpty()) {
            val timing = model.position + model.lyricOffset
            val text = buildAnnotatedString {
                line.syllables.forEach { unit ->
                    withStyle(SpanStyle(color = if (unit.time <= timing) Color.White else inactive)) { append(unit.text) }
                }
            }
            Text(text, fontSize = fontSize.sp, lineHeight = lineHeight, fontWeight = FontWeight.Bold)
        } else {
            Text(line.text, fontSize = fontSize.sp, lineHeight = lineHeight, fontWeight = FontWeight.Bold, color = textColor)
        }
        if (!tablet && romanization != null) {
            Text(romanization, style = MaterialTheme.typography.bodySmall, color = annotation)
        }
        if (model.showTranslation) line.translation?.let {
            if (tablet) Text(it, Modifier.padding(top = 6.dp), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = annotation)
            else Text(it, style = MaterialTheme.typography.bodySmall, color = annotation)
        }
    }
}

private fun Modifier.lyricEdgeFade(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val fade = Brush.verticalGradient(0f to Color.Transparent, .10f to Color.Black, .90f to Color.Black,
            1f to Color.Transparent)
        onDrawWithContent {
            drawContent()
            drawRect(fade, blendMode = BlendMode.DstIn)
        }
    }
