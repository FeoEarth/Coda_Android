package org.feoearth.coda

import android.animation.ValueAnimator
import android.app.UiModeManager
import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyLayoutScrollScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal class LyricsPresentation(
    val visible: Boolean,
    val transitioning: Boolean,
    val controlsVisible: Boolean,
    val onScrollControls: ((Boolean) -> Unit)?,
)

internal val LocalLyricsPresentation = compositionLocalOf { LyricsPresentation(false, false, true, null) }

@Composable
internal fun LyricsPanel(model: CodaModel, track: Track?, state: LazyListState, controls: LyricControlsInsets) {
    val loading = model.lyricsStore.forTrack(track)
    val document = loading.document
    val lines = document?.lines.orEmpty()
    if (lines.isEmpty()) {
        val plain = document?.plain
        if (plain != null) {
            SelectionContainer(Modifier.fillMaxSize().padding(bottom = controls.visible).verticalScroll(rememberScrollState())) {
                Text(plain, Modifier.fillMaxWidth().padding(vertical = 24.dp), style = MaterialTheme.typography.headlineSmall)
            }
        } else Box(Modifier.fillMaxSize().padding(bottom = controls.visible)) {
            CenterMessage {
                when {
                    document?.instrumental == true -> Text("纯音乐，请欣赏")
                    track == null -> Text("未在播放", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    loading.status == LyricStatus.Idle || loading.status == LyricStatus.Loading ->
                        CircularProgressIndicator(Modifier.size(28.dp))
                    else -> {
                        Text(loading.message ?: "暂无同步歌词", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { model.lyricsStore.refresh(track) }) { Text("重试") }
                    }
                }
            }
        }
        return
    }

    val presentation = LocalLyricsPresentation.current
    val currentPresentation by rememberUpdatedState(presentation)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = presentation.visible && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val suppressBlur = !lifecycle.isAtLeast(Lifecycle.State.RESUMED) ||
        !LocalWindowInfo.current.isWindowFocused
    val reduced = !ValueAnimator.areAnimatorsEnabled()
    val contrast = if (Build.VERSION.SDK_INT >= 34) {
        (LocalContext.current.getSystemService(UiModeManager::class.java)?.contrast ?: 0f) > 0
    } else false
    val density = LocalDensity.current
    val timeline = remember(lines) { LyricPlaybackTimeline(lines) }
    val timing = remember(lines) { lines.map { line -> lazy(LazyThreadSafetyMode.NONE) { LyricInkTiming(line) } } }
    val frame = remember(track?.id, timeline) {
        Snapshot.withoutReadObservation { LyricFrame(timeline, model.lyricPlaybackClock, model.lyricOffset) }
    }
    LaunchedEffect(model, frame, visible) {
        if (!visible) return@LaunchedEffect
        model.updatePosition()
        snapshotFlow {
            if (currentPresentation.transitioning) null else model.lyricPlaybackClock to model.lyricOffset
        }.collectLatest { playback ->
            if (playback != null) frame.run(playback.first, playback.second, timing)
        }
    }

    var browsing by remember(track?.id, state) { mutableStateOf(false) }
    var lastUserScroll by remember(track?.id, state) { mutableLongStateOf(0L) }
    var feedback by remember(frame) { mutableStateOf<LyricSeekFeedback?>(null) }
    val motion = remember(track?.id, state) { LyricScrollMotion() }
    val rowKeys = remember(lines) {
        val occurrences = mutableMapOf<String, Int>()
        lines.map { line ->
            val key = LyricTextIdentity.key(line.text).ifEmpty { line.text }
            val count = occurrences.getOrDefault(key, 0)
            occurrences[key] = count + 1
            "$key/$count"
        }
    }
    val hideThreshold = with(density) { 200.dp.toPx() }
    val scrollInput = remember(frame, motion, hideThreshold) {
        object : NestedScrollConnection {
            private val tracker = LyricScrollVisibility()
            private var flinging = false
            private var dragging = false
            private var interfaceVisible = currentPresentation.controlsVisible

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    if (!dragging) tracker.begin(currentPresentation.controlsVisible)
                    dragging = true
                    browsing = true
                    feedback = null
                    motion.cascade = null
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput || flinging && browsing) {
                    if (consumed.y != 0f) lastUserScroll = System.nanoTime()
                    val interfaceState = currentPresentation
                    if (interfaceVisible != interfaceState.controlsVisible) {
                        interfaceVisible = interfaceState.controlsVisible
                        tracker.begin(interfaceVisible)
                    }
                    tracker.update(-consumed.y, hideThreshold)?.let { interfaceState.onScrollControls?.invoke(it) }
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                flinging = browsing
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                flinging = false
                dragging = false
                return Velocity.Zero
            }
        }
    }
    LaunchedEffect(state, browsing, visible) {
        if (!browsing || !visible) return@LaunchedEffect
        snapshotFlow { state.isScrollInProgress to lastUserScroll }.collectLatest { (moving, _) ->
            if (!moving) {
                delay(3_000)
                browsing = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewport = constraints.maxHeight
            val width = constraints.maxWidth
            val focus = lyricViewportPadding(maxHeight, controls).calculateTopPadding()
            val showTranslation = model.showTranslation
            val showRomanization = model.showRomanization
            var positioned by remember(track?.id, state, viewport, width, focus, visible) { mutableStateOf(false) }
            LaunchedEffect(frame, motion, visible, viewport, width, focus, showTranslation, showRomanization, reduced) {
                if (!visible) {
                    feedback = null
                    browsing = false
                    motion.cascade = null
                    return@LaunchedEffect
                }
                var previous: LyricFollowRequest? = null
                snapshotFlow {
                    if (currentPresentation.transitioning && positioned) return@snapshotFlow null
                    val cursor = frame.cursor
                    val tap = feedback
                    LyricFollowRequest(tap?.index ?: cursor.focus, tap?.revision ?: cursor.revision, cursor.offset, tap, browsing)
                }.collectLatest { request ->
                    if (request == null) return@collectLatest
                    val old = previous
                    previous = request
                    if (request.browsing) return@collectLatest
                    val jumped = request.tap == null && (old == null || old.revision != request.revision || old.offset != request.offset)
                    val animate = positioned && !reduced && !jumped && request.index >= 0
                    if (request.tap == null && old?.tap != null && old.index == request.index && !old.browsing &&
                        !state.isScrollInProgress && state.focusDistance(request.index)?.let { abs(it) <= 2f } == true) {
                        return@collectLatest
                    }
                    val clock = model.lyricPlaybackClock
                    val time = clock.position(System.nanoTime()) + model.lyricOffset / 1000.0
                    val remaining = if (request.tap == null && request.index >= 0) {
                        timeline.timeUntilFollowingLine(request.index, time, clock.rate)
                    } else null
                    val gap = if (request.tap == null && old?.browsing == false) timeline.timedWordGap(old.index, request.index) else null
                    state.followLyric(request.index.coerceAtLeast(0), viewport, motion, animate, remaining, gap)
                    positioned = true
                }
            }
            LaunchedEffect(frame, feedback) {
                val tap = feedback ?: return@LaunchedEffect
                delay(if (reduced) 150 else 380)
                withTimeoutOrNull(2_000) {
                    snapshotFlow {
                        frame.cursor.focus == tap.index && state.focusDistance(tap.index)?.let { abs(it) <= 2f } == true
                    }.first { it }
                }
                feedback = null
            }
            LaunchedEffect(frame, feedback) {
                val tap = feedback ?: return@LaunchedEffect
                snapshotFlow { frame.cursor }.first { cursor ->
                    cursor.revision >= tap.revision && cursor.focus != tap.index
                }
                feedback = null
            }

            val fontSize = (36f + (maxWidth.value - 600f) * .035f).roundToInt().coerceIn(36, 48)
            val maskBottom = if (maxHeight > 0.dp) ((maxHeight - controls.visible) / maxHeight).coerceIn(.12f, 1f) else 1f
            val maskProgress = animateFloatAsState(maskBottom,
                if (reduced) snap() else tween(340, easing = LyricEaseInOut), label = "Lyric viewport fade")
            val measurer = rememberTextMeasurer(cacheSize = 0)
            val cursor = frame.cursor
            val tapped = feedback?.index
            val distanceOrigin = (tapped ?: cursor.focus).coerceAtLeast(0)
            LazyColumn(
                Modifier.fillMaxSize().testTag("syncedLyricsScroll")
                    .graphicsLayer { alpha = if (positioned || !visible) 1f else 0f }
                    .lyricEdgeFade(maskProgress).nestedScroll(scrollInput),
                state = state,
                userScrollEnabled = visible,
                contentPadding = PaddingValues(top = focus, bottom = maxHeight - focus),
                verticalArrangement = Arrangement.spacedBy((25f * fontSize / 36f).dp),
            ) {
                itemsIndexed(lines, key = { index, _ -> rowKeys[index] }) { index, line ->
                    PlayerLyricRow(
                        line = line,
                        timings = timing[index].value.glyphs,
                        index = index,
                        distance = (index - distanceOrigin).coerceIn(-6, 6),
                        active = index in cursor.active,
                        browsing = browsing,
                        seekTarget = tapped == index,
                        fontSize = fontSize,
                        width = width,
                        measurer = measurer,
                        showTranslation = showTranslation,
                        showRomanization = showRomanization,
                        reduceMotion = reduced,
                        highContrast = contrast,
                        suppressBlur = suppressBlur,
                        readTime = { frame.inkTime },
                        scrollOffset = { motion.cascade?.offset(index) ?: 0f },
                    ) {
                        feedback = LyricSeekFeedback(index, model.lyricPlaybackClock.revision + 1)
                        browsing = false
                        model.seek((line.time - model.lyricOffset).coerceAtLeast(0L))
                    }
                }
            }
        }
    }
}

private val LyricEaseInOut = CubicBezierEasing(.42f, 0f, .58f, 1f)

private class LyricSeekFeedback(val index: Int, val revision: Int)

private data class LyricFollowRequest(
    val index: Int, val revision: Int, val offset: Long, val tap: LyricSeekFeedback?, val browsing: Boolean,
)

private data class LyricFocus(val focus: Int, val active: Set<Int>, val revision: Int, val offset: Long)

private class LyricInkTiming(line: LyricLine) {
    val glyphs = KaraokeTiming.glyphs(line)
    val first = glyphs.minOfOrNull { it.beginsAt } ?: Double.POSITIVE_INFINITY
    val last = glyphs.maxOfOrNull { it.settledAt } ?: Double.NEGATIVE_INFINITY
}

private class LyricFrame(
    private val timeline: LyricPlaybackTimeline, clock: LyricPlaybackClock, offset: Long,
) {
    private val initialTime = clock.position(System.nanoTime()) + offset / 1000.0
    var inkTime by mutableDoubleStateOf(initialTime)
        private set
    var cursor by mutableStateOf(timeline.position(initialTime).let { LyricFocus(it.focus, it.active, clock.revision, offset) })
        private set

    suspend fun run(clock: LyricPlaybackClock, offset: Long, timing: List<Lazy<LyricInkTiming>>) {
        var now = System.nanoTime()
        while (true) {
            val time = clock.position(now) + offset / 1000.0
            val position = timeline.position(time)
            cursor = LyricFocus(position.focus, position.active, clock.revision, offset)
            var firstInk = Double.POSITIVE_INFINITY
            var lastInk = Double.NEGATIVE_INFINITY
            var animate = false
            var next = position.nextTransition?.minus(timeline.advance) ?: Double.POSITIVE_INFINITY
            for (index in position.active) {
                val ink = timing[index].value
                firstInk = minOf(firstInk, ink.first)
                lastInk = maxOf(lastInk, ink.last)
                if (time >= ink.first && time < ink.last) animate = true
                if (time < ink.first) next = minOf(next, ink.first)
            }
            // Keep an identical draw value outside the visible effects window.
            if (firstInk <= lastInk) inkTime = time.coerceIn(Math.nextDown(firstInk), lastInk)
            if (clock.rate <= 0) return
            now = if (animate) {
                withFrameNanos { System.nanoTime() }
            } else {
                if (!next.isFinite()) return
                delay(ceil((next - time) * 1000 / clock.rate).toLong().coerceAtLeast(1))
                System.nanoTime()
            }
        }
    }
}

private class LyricScrollMotion {
    var cascade by mutableStateOf<LyricCascadeFrame?>(null)
}

private data class LyricCascadeFrame(val plan: LyricCascade, val progress: Float) {
    fun offset(index: Int): Float = plan.offset(index, progress)
}

private fun LazyListState.focusDistance(index: Int): Float? =
    layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.let { it.offset + it.focusOffset().toFloat() }

private fun LazyListItemInfo.focusOffset(): Int = (size * LyricFocusAnchor).roundToInt()

@OptIn(ExperimentalFoundationApi::class)
private suspend fun LazyListState.followLyric(
    target: Int, viewport: Int, motion: LyricScrollMotion, animated: Boolean, remaining: Double?, wordGap: Double?,
) = scroll {
    val lazyScope = LazyLayoutScrollScope(this@followLyric, this)
    if (target !in 0 until lazyScope.itemCount) {
        motion.cascade = null
        return@scroll
    }
    val layout = layoutInfo
    val distance = focusDistance(target)
    val prior = motion.cascade
    val plan = if (animated && (remaining == null || remaining >= .12) && distance != null &&
        abs(distance) in 1f..<viewport * .75f) {
        val mounted = layout.visibleItemsInfo
        val visible = mounted.filter { row ->
            val start = row.offset + layout.beforeContentPadding
            val currentTop = start + (prior?.offset(row.index) ?: 0f)
            val targetTop = start - distance
            (currentTop < viewport && currentTop + row.size > 0) || (targetTop < viewport && targetTop + row.size > 0)
        }
        val rows = if (visible.isEmpty()) emptyList() else mounted.map { it.index }
            .filter { it in visible.first().index..visible.last().index }
        val ordered = if (distance < 0) rows.sortedDescending() else rows.sorted()
        LyricCascade(distance, ordered, wordGap?.let { LyricFollowSpring.timedWord(it) } ?: LyricFollowSpring.LineChange,
            remaining) { prior?.offset(it) ?: 0f }
    } else null

    if (plan != null) {
        motion.cascade = LyricCascadeFrame(plan, 0f)
        animateCascade(plan, motion)
    } else if (animated && (distance == null || abs(distance) >= 1)) {
        val far = target - lazyScope.firstVisibleItemIndex
        if (abs(far) > 16) lazyScope.snapToItem(if (far > 0) target - 6 else target + 6)
        val duration = (remaining ?: .35).coerceIn(.10, .35)
        var lastProgress = 0f
        animateLyricScroll(duration) { fraction ->
            val progress = LyricEaseInOut.transform(fraction.toFloat())
            val now = focusDistance(target) ?: lazyScope.calculateDistanceTo(target).toFloat()
            val step = if (lastProgress < 1f) (progress - lastProgress) / (1f - lastProgress) else 1f
            scrollBy(now * step)
            motion.cascade = prior?.let { LyricCascadeFrame(it.plan, it.progress + (1 - it.progress) * progress) }
            lastProgress = progress
        }
    }
    // Resolve the alignment from the mounted height, including annotations and wrapped lyrics.
    if (layoutInfo.visibleItemsInfo.none { it.index == target }) lazyScope.snapToItem(target)
    val offset = layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.focusOffset() ?: 0
    lazyScope.snapToItem(target, offset)
    motion.cascade = null
}

private suspend fun ScrollScope.animateCascade(plan: LyricCascade, motion: LyricScrollMotion) {
    var moved = 0f
    animateLyricScroll(plan.duration) { fraction ->
        val desired = plan.distance * plan.spring.progress(fraction)
        moved += scrollBy(desired - moved)
        motion.cascade = LyricCascadeFrame(plan, moved / plan.distance)
    }
}

private suspend inline fun animateLyricScroll(duration: Double, crossinline draw: (Double) -> Unit) {
    val start = withFrameNanos { it }
    var fraction = 0.0
    while (fraction < 1) {
        fraction = withFrameNanos { ((it - start) / (duration * 1e9)).coerceIn(0.0, 1.0) }
        draw(fraction)
    }
}

private fun Modifier.lyricEdgeFade(bottom: State<Float>): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val end = bottom.value
    val fade = Brush.verticalGradient(
        0f to Color.Transparent,
        minOf(.10f, end * .2f) to Color.Black,
        maxOf(.10f, end - .10f) to Color.Black,
        end to Color.Transparent,
        1f to Color.Transparent,
    )
    onDrawWithContent {
        drawContent()
        drawRect(fade, blendMode = BlendMode.DstIn)
    }
}
