// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import android.content.SharedPreferences
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

internal const val QISHUI_HISTORY_REVISION = "qishui-history-revision"

internal class QishuiHistoryReporter(private val preferences: SharedPreferences, private val player: Player,
    private val resource: () -> ResolvedPlayback?,
) : Player.Listener {
    private data class Submission(val track: Track, val session: Map<String, String>)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outgoing = Channel<Submission>(32)
    private var slot: Pair<Int, String?>? = null
    private val sent = mutableSetOf<Pair<String, String>>()

    init {
        player.addListener(this)
        worker.launch {
            for (entry in outgoing) {
                if (!Qishui.hasSameSession(entry.session)) continue
                if (runCatching { Qishui.appendRecentPlay(entry.track, entry.session) }.isSuccess &&
                    Qishui.hasSameSession(entry.session)) {
                    preferences.edit().putLong(QISHUI_HISTORY_REVISION, System.currentTimeMillis()).apply()
                }
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val next = player.currentMediaItemIndex to mediaItem?.mediaId
        if (slot != next || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            slot = next
            sent.clear()
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (!player.isPlaying) return
        val actual = resource()?.takeIf { it.origin.track.playbackProvider == MusicProvider.Qishui } ?: return
        val account = Qishui.credentials
        val id = account["userid"]?.takeIf { it == actual.account } ?: return
        val track = actual.origin.track
        val key = id to track.id
        if (sent.add(key) && !outgoing.trySend(Submission(track, account)).isSuccess) sent.remove(key)
    }

    fun close() {
        player.removeListener(this)
        outgoing.close()
        worker.cancel()
    }
}
