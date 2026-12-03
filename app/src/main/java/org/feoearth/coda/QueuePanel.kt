package org.feoearth.coda

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs

private val QueueShape = RoundedCornerShape(14.dp)
private val HandleWidth = 48.dp

private data class QueueDrag(
    val snapshot: PlaybackQueue,
    val from: Int,
    val to: Int,
    val touchY: Float,
    val grabOffset: Float,
    val rowHeight: Int,
) {
    val rowTop: Float get() = touchY - grabOffset
}

private fun LazyListState.target(drag: QueueDrag): Int {
    val layout = layoutInfo
    val center = drag.rowTop + drag.rowHeight / 2f + layout.viewportStartOffset
    val visible = layout.visibleItemsInfo
    return visible.firstOrNull { center >= it.offset && center < it.offset + it.size }?.index
        ?: if (center < (visible.firstOrNull()?.offset ?: 0)) visible.firstOrNull()?.index ?: drag.to
        else visible.lastOrNull()?.index ?: drag.to
}

@Composable
internal fun QueuePanel(model: CodaModel) {
    val queue = model.playbackQueue
    if (queue.slots.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) { Text("播放队列是空的") }
        return
    }
    val list = rememberLazyListState(queue.slots.indexOfFirst { it.timelineIndex == model.queueIndex }.coerceAtLeast(0))
    val latestQueue by rememberUpdatedState(queue)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    var drag by remember { mutableStateOf<QueueDrag?>(null) }
    val active = drag?.takeIf { it.snapshot.generation == queue.generation }
    val rows = remember(queue, active?.from, active?.to) {
        if (active == null) queue.slots else queue.preview(active.from, active.to)
    }
    fun keepViewport() = list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)

    fun preview(gesture: QueueDrag) {
        val destination = list.target(gesture)
        if (destination != (drag?.to ?: gesture.from)) {
            // During a preview, keep the viewport anchored to its position rather than to a moved row's key.
            keepViewport()
        }
        drag = gesture.copy(to = destination)
    }

    LaunchedEffect(active != null, queue.generation, edge) {
        if (active == null) return@LaunchedEffect
        var lastFrame = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsed = ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, .05f)
            lastFrame = now
            val current = drag ?: break
            val height = list.layoutInfo.viewportSize.height
            val band = minOf(edge, height / 3f)
            if (band <= 0f) continue
            val top = ((band - current.touchY) / band).coerceIn(0f, 1f)
            val bottom = ((current.touchY - (height - band)) / band).coerceIn(0f, 1f)
            val step = (bottom - top) * band * 12f * elapsed
            if (step != 0f && list.scrollBy(step) != 0f) {
                drag?.let(::preview)
            }
        }
    }

    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(rtl) {
        if (size.width < HandleWidth.toPx()) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val snapshot = latestQueue
            val distanceFromEnd = if (rtl) down.position.x else size.width - down.position.x
            if (snapshot.slots.size < 2 || distanceFromEnd > HandleWidth.toPx()) return@awaitEachGesture
            val layout = list.layoutInfo
            val startY = down.position.y + layout.viewportStartOffset
            val row = layout.visibleItemsInfo.firstOrNull { startY >= it.offset && startY < it.offset + it.size }
                ?: return@awaitEachGesture
            if (row.index !in snapshot.slots.indices) return@awaitEachGesture
            val gesture = QueueDrag(snapshot, row.index, row.index, down.position.y, startY - row.offset, row.size)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val touch = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (touch.isConsumed || event.changes.count { it.pressed } > 1 ||
                        latestQueue.generation != snapshot.generation) break
                    if (!touch.pressed) {
                        drag?.let { finished ->
                            touch.consume()
                            val destination = list.target(finished.copy(touchY = touch.position.y))
                            if (destination != finished.from) {
                                keepViewport()
                                model.moveInQueue(snapshot, finished.from, destination)
                            }
                        }
                        break
                    }
                    val delta = touch.position - down.position
                    if (drag == null && abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                    if (drag == null && abs(delta.y) <= viewConfiguration.touchSlop) continue
                    touch.consume()
                    preview((drag ?: gesture).copy(touchY = touch.position.y))
                }
            } finally {
                drag = null
            }
        }
    }) {
        LazyColumn(
            Modifier.fillMaxSize(), state = list,
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            itemsIndexed(rows, key = { _, slot -> slot.timelineIndex }) { index, slot ->
                val picked = active?.snapshot?.slots?.get(active.from) == slot
                var menu by remember { mutableStateOf(false) }
                QueueRow(slot.track, model.queueIndex == slot.timelineIndex,
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                        .then(if (picked) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
                    moving = active != null, canReorder = rows.size > 1,
                    onPlay = { model.seekQueue(slot.timelineIndex) },
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }, enabled = active == null) {
                                Icon(Icons.Default.MoreVert, "待播操作")
                            }
                            CodaMenu(menu, { menu = false }, "待播操作", anchorVisible = active == null, width = 178.dp) {
                                CodaMenuItem("上移", icon = Icons.Default.KeyboardArrowUp, enabled = index > 0) {
                                    menu = false
                                    model.moveInQueue(queue, index, index - 1)
                                }
                                CodaMenuItem("下移", icon = Icons.Default.KeyboardArrowDown, enabled = index < rows.lastIndex) {
                                    menu = false
                                    model.moveInQueue(queue, index, index + 1)
                                }
                                CodaMenuDivider()
                                CodaMenuItem("移出待播", icon = Icons.Default.Close, destructive = true) {
                                    menu = false
                                    model.removeFromQueue(slot.timelineIndex)
                                }
                            }
                        }
                    },
                )
            }
        }
        if (active != null) {
            val slot = active.snapshot.slots[active.from]
            QueueRow(slot.track, model.queueIndex == slot.timelineIndex,
                Modifier.zIndex(1f).graphicsLayer { translationY = active.rowTop }
                    .shadow(5.dp, QueueShape).clearAndSetSemantics {},
                moving = true, canReorder = true, onPlay = {},
                actions = { Spacer(Modifier.width(48.dp)) }, lifted = true)
        }
    }
}

@Composable
private fun QueueRow(
    track: Track,
    current: Boolean,
    modifier: Modifier,
    moving: Boolean,
    canReorder: Boolean,
    onPlay: () -> Unit,
    actions: @Composable () -> Unit,
    lifted: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        lifted -> colors.surfaceContainerHigh
        current -> colors.surfaceVariant
        else -> Color.Transparent
    }
    Row(
        modifier.fillMaxWidth().clip(QueueShape).background(background).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clickable(enabled = !moving, onClick = onPlay)
                .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track, Modifier.size(40.dp), pixels = 128)
            SongText(track, Modifier.weight(1f).padding(start = 12.dp))
        }
        actions()
        if (canReorder) Box(Modifier.width(HandleWidth).height(48.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Menu, "拖动排序", Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}
