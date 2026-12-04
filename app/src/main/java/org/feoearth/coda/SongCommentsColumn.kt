// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Coda's SongCommentsColumn.swift.
package org.feoearth.coda

import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlin.math.roundToInt

private val CommentTitle = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
private val CommentBody = TextStyle(fontSize = 17.sp, lineHeight = 22.sp)
private val CommentSecondary = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
private val CommentCaption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
private val ReplyButton = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)

@Composable
internal fun SongCommentsColumn(model: CodaModel, track: Track?, onLogin: () -> Unit, active: Boolean) {
    val provider = track?.playbackProvider
    if (track == null || provider == null) {
        CenterMessage { Text("本地歌曲没有平台评论") }
        return
    }
    val store = model.commentsStore(track)
    key(store) { SongCommentsContent(store, provider, onLogin, active) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SongCommentsContent(store: SongCommentsStore, provider: MusicProvider, onLogin: () -> Unit, active: Boolean) {
    val netease = provider == MusicProvider.Netease
    val context = LocalContext.current
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize
    val windowHeight = remember(windowSize, context) {
        if (Build.VERSION.SDK_INT >= 30) context.getSystemService(WindowManager::class.java)
            ?.currentWindowMetrics?.bounds?.height() ?: windowSize.height else windowSize.height
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val editor = remember { FocusRequester() }
    val postToast = rememberCodaToast()
    val list = rememberLazyListState()
    var editorFocused by remember { mutableStateOf(false) }
    var replyFocusPending by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SongComment?>(null) }
    var lastSent by remember { mutableIntStateOf(store.sent) }
    var columnBottom by remember { mutableIntStateOf(0) }
    val ime = WindowInsets.ime
    val imeStart = WindowInsets.imeAnimationSource
    val navigation = WindowInsets.navigationBars
    val dockedKeyboard by remember(ime, imeStart, navigation, density) {
        derivedStateOf {
            maxOf(ime.getBottom(density), imeStart.getBottom(density)) > navigation.getBottom(density)
        }
    }
    val draggingKeyboard = active && editorFocused && dockedKeyboard && Build.VERSION.SDK_INT >= 30
    val menuOpen = codaMenuIsOpen()

    BackHandler(active && editorFocused && dockedKeyboard) {
        keyboard?.hide()
        focus.clearFocus()
    }
    LaunchedEffect(store, active) {
        if (active) store.open()
        else {
            if (editorFocused) {
                focus.clearFocus()
                keyboard?.hide()
            }
            replyFocusPending = false
            deleting = null
        }
    }
    LaunchedEffect(store, list, active) {
        if (!active) return@LaunchedEffect
        snapshotFlow { store.hasPendingRefresh && !list.isScrollInProgress && !list.canScrollBackward }
            .collect { ready -> if (ready && store.applyRefresh()) list.requestScrollToItem(0) }
    }
    LaunchedEffect(replyFocusPending, menuOpen, active) {
        if (replyFocusPending && active && !menuOpen) {
            editor.requestFocus()
            keyboard?.show()
            replyFocusPending = false
        }
    }
    LaunchedEffect(store.sent, active) {
        if (store.sent != lastSent) {
            lastSent = store.sent
            if (active) {
                focus.clearFocus()
                keyboard?.hide()
                list.requestScrollToItem(0)
                postToast("评论已发送")
            }
        }
    }
    if (Build.VERSION.SDK_INT < 30) LaunchedEffect(list, active, editorFocused, dockedKeyboard) {
        if (active && editorFocused && dockedKeyboard) list.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) keyboard?.hide()
        }
    }

    val reply: (SongComment) -> Unit = { comment ->
        if (!store.canWrite) onLogin()
        else if (!store.isSubmitting) {
            store.reply(comment)
            replyFocusPending = true
        }
    }
    if (active) {
        val pendingDeletion = deleting
        if (pendingDeletion != null) {
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("删除这条评论？") },
                confirmButton = {
                    TextButton(onClick = {
                        deleting = null
                        store.delete(pendingDeletion)
                    }) {
                        Text("删除评论", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
            )
        } else store.actionError?.let { message ->
            AlertDialog(onDismissRequest = store::dismissActionError, title = { Text("评论操作失败") },
                text = { Text(message) }, confirmButton = { TextButton(onClick = store::dismissActionError) { Text("好") } })
        }
    }

    // Measure the full panel separately from the content that moves above the IME.
    Box(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
        columnBottom = coordinates.localToWindow(Offset(0f, coordinates.size.height.toFloat())).y.roundToInt()
    }) {
        BoxWithConstraints(Modifier.fillMaxSize().layout { measurable, constraints ->
            val bottom = ime.getBottom(this)
            val overlap = columnBottom - (windowHeight - bottom)
            val padding = if (active && bottom > navigation.getBottom(this) && windowHeight > 0 && overlap > 0) {
                (overlap + 12.dp.roundToPx()).coerceAtMost(constraints.maxHeight)
            } else 0
            val content = measurable.measure(constraints.offset(vertical = -padding))
            layout(content.width, content.height + padding) { content.placeRelative(0, 0) }
        }) {
            val compactComposer = dockedKeyboard && maxHeight < 100.dp
            // Size the composer first. The header and list share the space above it.
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().clipToBounds(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CommentsHeader(store, sortable = provider != MusicProvider.Kugou, active = active) { option ->
                        if (store.select(option)) list.requestScrollToItem(0)
                    }
                    CommentsList(store, list, Modifier.weight(1f).fillMaxWidth(), netease, active,
                        refreshEnabled = !dockedKeyboard, draggingKeyboard = draggingKeyboard, onLogin, reply) { deleting = it }
                }
                if (netease) CommentComposer(store, editor, { editorFocused = it }, compactComposer, active, onLogin)
            }
        }
    }
}

@Composable
private fun CommentsHeader(store: SongCommentsStore, sortable: Boolean, active: Boolean, onSort: (SongCommentSort) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val titleWidth = with(LocalDensity.current) { (22.sp * 4).toDp() }
        val sortWidth = (maxWidth - titleWidth - 16.dp).coerceIn(0.dp, 164.dp)
        if (sortable && sortWidth < 88.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("歌曲评论", style = CommentTitle, color = Color.White)
                CommentOrder(store, Modifier.widthIn(max = 164.dp).fillMaxWidth(), active, onSort)
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("歌曲评论", Modifier.weight(1f), style = CommentTitle, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sortable) CommentOrder(store, Modifier.width(sortWidth), active, onSort)
        }
    }
}

@Composable
private fun CommentOrder(store: SongCommentsStore, modifier: Modifier, active: Boolean, onSort: (SongCommentSort) -> Unit) {
    BoxWithConstraints(modifier.height(32.dp).clip(RoundedCornerShape(8.dp))
        .background(Color.White.copy(alpha = .12f)).padding(2.dp)
        .selectableGroup().semantics { contentDescription = "评论排序" }) {
        val half = maxWidth / 2
        val offset by animateDpAsState(if (store.sort == SongCommentSort.Hot) 0.dp else half,
            tween(160), label = "Comment sort")
        Box(Modifier.offset(x = offset).width(half).fillMaxHeight()
            .background(Color.White.copy(alpha = .22f), RoundedCornerShape(6.dp)))
        Row(Modifier.fillMaxSize()) {
            SongCommentSort.entries.forEach { option ->
                val selected = store.sort == option
                Box(Modifier.weight(1f).fillMaxHeight().selectable(selected, active && !store.isSubmitting, role = Role.Tab) {
                    onSort(option)
                }, contentAlignment = Alignment.Center) {
                    Text(option.title, maxLines = 1, style = CommentCaption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                        color = Color.White.copy(alpha = if (store.isSubmitting) .50f else if (selected) 1f else .78f))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CommentsList(
    store: SongCommentsStore, list: LazyListState, modifier: Modifier, netease: Boolean, active: Boolean,
    refreshEnabled: Boolean, draggingKeyboard: Boolean,
    onLogin: () -> Unit, onReply: (SongComment) -> Unit, onDelete: (SongComment) -> Unit,
) {
    val refresh = rememberPullToRefreshState()
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    Box(modifier.pullToRefresh(isRefreshing = store.isRefreshing, state = refresh, enabled = active && refreshEnabled,
        onRefresh = { store.reload(pull = true) })) {
        val keyboardScroll = if (draggingKeyboard) Modifier.imeNestedScroll() else Modifier
        LazyColumn(Modifier.fillMaxSize().then(keyboardScroll), state = list, userScrollEnabled = active, overscrollEffect = null,
            contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (store.comments.isEmpty()) item(key = "comments-status") {
                Column(Modifier.fillMaxWidth().heightIn(min = 140.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                    val error = store.errorMessage
                    when {
                        store.isLoading -> CommentProgress()
                        error != null -> {
                            Text(error, style = CommentBody, textAlign = TextAlign.Center, color = Color.White.copy(alpha = .65f))
                            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = .1f))) {
                                CommentAction("重新加载", active, onClick = { store.reload() })
                            }
                            if (netease && !store.canWrite) CommentAction("登录网易云音乐", active, onClick = onLogin)
                        }
                        else -> Text("还没有评论，来说说你的感受吧", style = CommentBody, color = Color.White.copy(alpha = .60f),
                            textAlign = TextAlign.Center)
                    }
                }
            }
            store.refreshError?.let { error ->
                item(key = "comments-refresh-error") {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error, style = CommentCaption, color = Color.White.copy(alpha = .60f), textAlign = TextAlign.Center)
                        CommentAction("重新刷新", active, onClick = { store.reload(pull = true) })
                    }
                }
            }
            items(store.comments, key = { "comment:${it.id}" }, contentType = { "comment" }) { comment ->
                val busy = comment.id in store.busyCommentIDs
                val like = { if (store.canWrite) store.toggleLike(comment) else onLogin() }
                CommentRow(comment, dateFormat, numbers, netease && active, store.canDelete(comment), busy,
                    canReply = !store.isSubmitting, onLike = like, onReply = { onReply(comment) }, onDelete = { onDelete(comment) })
            }
            if (store.hasMore) item(key = "comments-next-page") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val error = store.loadMoreError
                    if (error != null) Text(error, style = CommentCaption, color = Color.White.copy(alpha = .60f),
                        textAlign = TextAlign.Center)
                    if (store.isLoadingMore) {
                        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) { CommentProgress() }
                    } else CommentAction(if (error == null) "加载更多" else "重试", active && !store.isLoading,
                        Modifier.fillMaxWidth(), onClick = store::loadMore)
                }
            }
        }
        PullToRefreshDefaults.Indicator(state = refresh, isRefreshing = store.isRefreshing,
            modifier = Modifier.align(Alignment.TopCenter), color = Color.White, containerColor = Color(0xFF29292D))
    }
}

@Composable
private fun CommentRow(
    comment: SongComment, dateFormat: DateFormat, numbers: NumberFormat, interactive: Boolean, own: Boolean, busy: Boolean,
    canReply: Boolean, onLike: () -> Unit, onReply: () -> Unit, onDelete: () -> Unit,
) {
    var showingMenu by remember { mutableStateOf(false) }
    val openMenu = if (interactive) Modifier.pointerInput(comment.id) {
        detectTapGestures(onLongPress = { showingMenu = true })
    }.semantics {
        onLongClick(label = "评论操作") {
            showingMenu = true
            true
        }
    } else Modifier
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().then(openMenu), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CommentAvatar(comment.user.avatarUrl)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(comment.user.nickname, style = CommentSecondary.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White.copy(alpha = .70f))
                        comment.time?.let { time ->
                            val date = remember(time, dateFormat) { dateFormat.format(Date(time)) }
                            Text(date, style = CommentCaption, color = Color.White.copy(alpha = .40f))
                        }
                    }
                    val count = remember(comment.likedCount, numbers) { numbers.format(comment.likedCount) }
                    val alpha = if (busy) .35f else if (comment.liked) 1f else .50f
                    val tint = Color.White.copy(alpha = alpha)
                    val action = if (comment.liked) "取消点赞" else "点赞评论"
                    Row(Modifier.sizeIn(minWidth = 44.dp, minHeight = 34.dp).clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = interactive && !busy, role = Role.Button, onClickLabel = action, onClick = onLike),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                        Text(count, style = CommentCaption, color = tint)
                        Icon(if (comment.liked) PlayerIcons.CommentLiked else PlayerIcons.CommentLike, null, Modifier.size(14.dp), tint = tint)
                    }
                }
                SelectionContainer {
                    Text(comment.content, style = CommentBody, color = Color.White.copy(alpha = .90f))
                }
                for (quote in comment.beReplied) {
                    val author = quote.user?.nickname?.takeIf(String::isNotBlank)?.let { "@$it：" }.orEmpty()
                    Text(author + (quote.content ?: "原评论已删除"), Modifier.fillMaxWidth()
                        .background(Color.White.copy(alpha = .06f), RoundedCornerShape(8.dp)).padding(12.dp),
                        style = CommentSecondary, color = Color.White.copy(alpha = .55f))
                }
                Box(Modifier.clickable(enabled = interactive && canReply, role = Role.Button, onClick = onReply)) {
                    Text("回复", style = ReplyButton, color = Color.White.copy(alpha = .50f))
                }
            }
        }
        CodaMenu(showingMenu, { showingMenu = false }, "评论操作", anchorVisible = interactive,
            alignment = Alignment.Start, preferAbove = true, width = 192.dp) {
            CodaMenuItem("回复", PlayerIcons.Comments, enabled = canReply) {
                showingMenu = false
                onReply()
            }
            if (own) CodaMenuItem("删除评论", Icons.Default.Delete, enabled = !busy, destructive = true) {
                showingMenu = false
                onDelete()
            }
        }
    }
}

@Composable
private fun CommentAvatar(url: String?) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(Color.White.copy(alpha = .09f)), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Person, null, Modifier.size(20.dp), tint = Color.White.copy(alpha = .32f))
        if (url != null) AsyncImage(remember(url) { commentAvatarThumbnail(url) }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun CommentComposer(
    store: SongCommentsStore, editor: FocusRequester, onFocus: (Boolean) -> Unit, compact: Boolean, active: Boolean, onLogin: () -> Unit,
) {
    if (!store.canWrite) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = .10f)).clickable(enabled = active, role = Role.Button, onClick = onLogin),
            contentAlignment = Alignment.Center) {
            Text("登录后参与评论", style = CommentBody.copy(fontWeight = FontWeight.Medium), color = Color.White)
        }
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
        store.replyingTo?.let { reply ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("回复 @${reply.user.nickname}", Modifier.weight(1f), style = CommentCaption,
                    color = Color.White.copy(alpha = .65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.size(if (compact) 24.dp else 32.dp).clip(CircleShape)
                    .clickable(enabled = active && !store.isSubmitting, role = Role.Button, onClick = store::cancelReply),
                    contentAlignment = Alignment.Center) {
                    Icon(PlayerIcons.CancelReply, "取消回复", Modifier.size(16.dp), tint = Color.White.copy(alpha = .60f))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val padding = if (compact) 8.dp else 12.dp
            BasicTextField(value = store.draft, onValueChange = store::edit,
                modifier = Modifier.weight(1f).background(Color.White.copy(alpha = .09f), RoundedCornerShape(12.dp))
                    .focusRequester(editor).onFocusChanged { onFocus(it.isFocused) },
                enabled = active, readOnly = store.isSubmitting, minLines = 1, maxLines = if (compact) 1 else 4,
                textStyle = CommentBody.copy(color = Color.White.copy(alpha = .90f)), cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().padding(padding)) {
                        if (store.draft.isEmpty()) Text("写下你的感受…", color = Color.White.copy(alpha = .40f),
                            style = CommentBody, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            val enabled = active && !store.isSubmitting && store.draft.isNotBlank()
            Box(Modifier.size(42.dp).clip(CircleShape).background(Color.White.copy(alpha = .15f))
                .clickable(enabled = enabled, role = Role.Button, onClick = store::send), contentAlignment = Alignment.Center) {
                if (store.isSubmitting) CommentProgress()
                else Icon(PlayerIcons.SendComment, if (store.replyingTo == null) "发送评论" else "发送回复", Modifier.size(17.dp),
                    tint = Color.White.copy(alpha = if (enabled) 1f else .40f))
            }
        }
    }
}

@Composable
private fun CommentProgress() {
    CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
}

@Composable
private fun CommentAction(text: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center) {
        Text(text, style = CommentBody, color = Color.White.copy(alpha = if (enabled) 1f else .50f))
    }
}
