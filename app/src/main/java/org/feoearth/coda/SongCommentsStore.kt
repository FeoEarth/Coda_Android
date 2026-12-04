// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Coda's SongCommentsStore.swift.
package org.feoearth.coda

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal class SongCommentsSession(val accountId: String?, val cookies: Map<String, String>, val revision: Int = 0) {
    fun matches(other: SongCommentsSession) = accountId == other.accountId && cookies == other.cookies && revision == other.revision
}

internal class SongCommentsStore(
    private val track: Track,
    val session: SongCommentsSession,
    initialSort: SongCommentSort,
    parent: CoroutineScope,
    private val isCurrent: () -> Boolean,
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val neteaseId = track.id.toLongOrNull().takeIf { track.playbackProvider == MusicProvider.Netease }
    private var loadJob: Job? = null
    private var generation = 0L
    private val usedCursors = mutableSetOf<String>()
    private val deletedComments = mutableSetOf<String>()
    private var likesDuringLoad: MutableMap<String, Boolean>? = null
    private var cursor by mutableStateOf<String?>(null)
    private var pendingRefresh by mutableStateOf<CommentsPage?>(null)

    val trackId = track.id
    val canWrite = neteaseId != null && session.accountId != null && session.cookies.isNotEmpty()
    val hasMore get() = cursor != null
    val hasPendingRefresh get() = pendingRefresh != null
    var sort by mutableStateOf(initialSort)
        private set
    var comments by mutableStateOf<List<SongComment>>(emptyList())
        private set
    var isLoading by mutableStateOf(false)
        private set
    var isRefreshing by mutableStateOf(false)
        private set
    var isLoadingMore by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var refreshError by mutableStateOf<String?>(null)
        private set
    var loadMoreError by mutableStateOf<String?>(null)
        private set
    var busyCommentIDs by mutableStateOf<Set<String>>(emptySet())
        private set
    var isSubmitting by mutableStateOf(false)
        private set
    var actionError by mutableStateOf<String?>(null)
        private set
    var draft by mutableStateOf("")
        private set
    var replyingTo by mutableStateOf<SongComment?>(null)
        private set
    var sent by mutableIntStateOf(0)
        private set

    fun close() = scope.cancel()

    fun open() {
        if (!isLoading && !hasPendingRefresh) reload()
    }

    fun select(option: SongCommentSort): Boolean {
        if (!isCurrent() || sort == option || isSubmitting) return false
        sort = option
        clearList()
        reload()
        return true
    }

    fun reload(pull: Boolean = false) {
        if (!isCurrent() || !scope.isActive) return
        generation += 1
        loadJob?.cancel()
        pendingRefresh = null
        errorMessage = null
        refreshError = null
        loadMoreError = null
        isLoadingMore = false
        isLoading = true
        isRefreshing = pull || comments.isNotEmpty()
        loadPage(null)
    }

    fun applyRefresh(): Boolean {
        val page = pendingRefresh ?: return false
        if (!isCurrent()) return false
        if (isLoadingMore) {
            generation += 1
            loadJob?.cancel()
            likesDuringLoad = null
            isLoadingMore = false
        }
        pendingRefresh = null
        loadMoreError = null
        replaceFirstPage(page)
        return true
    }

    fun loadMore() {
        val next = cursor ?: return
        if (!isCurrent() || isLoading || isLoadingMore) return
        loadMoreError = null
        isLoadingMore = true
        loadPage(next)
    }

    private fun loadPage(offset: String?) {
        val request = generation
        val requestedSort = sort
        val likes = mutableMapOf<String, Boolean>()
        likesDuringLoad = likes
        loadJob = scope.launch {
            try {
                val page = runInterruptible(Dispatchers.IO) { SongComments.read(track, requestedSort, offset, session.cookies) }
                if (generation != request || !isCurrent()) return@launch
                val seen = mutableSetOf<String>()
                if (offset != null) comments.mapTo(seen, SongComment::id)
                val incoming = page.rows.asSequence().filter { it.id !in deletedComments && seen.add(it.id) }
                    .map { row -> likes[row.id]?.let { row.withLike(it) } ?: row }.toList()
                if (offset == null) {
                    val firstPage = page.copy(rows = incoming)
                    // Keep the currently paginated snapshot while the reader is away from the top.
                    if (comments.isNotEmpty()) pendingRefresh = firstPage else replaceFirstPage(firstPage)
                } else {
                    usedCursors += offset
                    comments = comments + incoming
                    cursor = page.next?.takeIf { incoming.isNotEmpty() && it !in usedCursors }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation != request || !isCurrent()) return@launch
                val message = error.localizedMessage ?: "评论加载失败"
                when {
                    offset != null -> loadMoreError = message
                    comments.isNotEmpty() -> refreshError = message
                    else -> errorMessage = message
                }
            } finally {
                if (generation == request) {
                    isLoading = false
                    isRefreshing = false
                    isLoadingMore = false
                    likesDuringLoad = null
                }
            }
        }
    }

    private fun replaceFirstPage(page: CommentsPage) {
        usedCursors.clear()
        comments = page.rows
        cursor = page.next?.takeIf { page.rows.isNotEmpty() }
    }

    private fun clearList() {
        comments = emptyList()
        cursor = null
        usedCursors.clear()
    }

    fun toggleLike(comment: SongComment) {
        val id = comment.id.toLongOrNull() ?: return
        val liked = !(comments.firstOrNull { it.id == comment.id } ?: comment).liked
        write(comment.id, { trackId -> Netease.changeCommentLike(trackId, id, liked, session.cookies) }) {
            likesDuringLoad?.set(comment.id, liked)
            fun updateLike(row: SongComment) = if (row.id == comment.id) row.withLike(liked) else row
            comments = comments.map(::updateLike)
            pendingRefresh = pendingRefresh?.let { it.copy(rows = it.rows.map(::updateLike)) }
        }
    }

    fun edit(text: String) {
        if (!isSubmitting && text.length <= 500) draft = text
    }

    fun reply(comment: SongComment) {
        if (canWrite && !isSubmitting && isCurrent()) replyingTo = comment
    }

    fun cancelReply() {
        if (!isSubmitting) replyingTo = null
    }

    fun dismissActionError() {
        actionError = null
    }

    fun send() {
        val text = draft.trim().takeIf { it.isNotEmpty() && it.length <= 500 } ?: return
        val replyId = replyingTo?.id?.toLongOrNull()
        write(null, { trackId -> Netease.sendComment(trackId, text, replyId, session.cookies) }) {
            draft = ""
            replyingTo = null
            if (sort != SongCommentSort.Latest) {
                sort = SongCommentSort.Latest
                clearList()
            }
            sent += 1
            reload()
        }
    }

    fun canDelete(comment: SongComment): Boolean = canWrite && comment.user.userId == session.accountId

    fun delete(comment: SongComment) {
        if (!canDelete(comment)) return
        val id = comment.id.toLongOrNull() ?: return
        write(comment.id, { trackId -> Netease.deleteComment(trackId, id, session.cookies) }) {
            deletedComments += comment.id
            if (comments.any { it.id == comment.id }) {
                comments = comments.filterNot { it.id == comment.id }
                cursor = cursor?.let {
                    val current = NeteaseCommentCursor.decode(it)
                    current.copy(offset = (current.offset - 1).coerceAtLeast(0)).encode()
                }
            }
            if (replyingTo?.id == comment.id) replyingTo = null
            reload()
        }
    }

    private fun write(commentId: String?, request: (Long) -> Unit, apply: () -> Unit) {
        val trackId = neteaseId ?: return
        if (!canWrite || !scope.isActive || !isCurrent()) return
        if (commentId == null) {
            if (isSubmitting) return
            isSubmitting = true
        } else {
            if (commentId in busyCommentIDs || commentId in deletedComments) return
            busyCommentIDs += commentId
        }
        scope.launch {
            try {
                runInterruptible(Dispatchers.IO) { request(trackId) }
                if (isCurrent()) apply()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent()) actionError = error.localizedMessage ?: "评论操作失败"
            } finally {
                if (commentId == null) isSubmitting = false else busyCommentIDs -= commentId
            }
        }
    }
}

private fun SongComment.withLike(value: Boolean): SongComment = if (liked == value) this else
    copy(liked = value, likedCount = (likedCount.toLong() + if (value) 1 else -1).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
