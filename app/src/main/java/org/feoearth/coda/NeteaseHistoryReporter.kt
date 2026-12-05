// SPDX-License-Identifier: GPL-3.0-only
// Session ordering and history reconciliation adapted from Coda's PlaybackHistoryReporter.
package org.feoearth.coda

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val NETEASE_HISTORY_REVISION = "netease-history-revision"
internal const val PLAYBACK_SOURCE_ID = "coda.playback-source"

@OptIn(UnstableApi::class)
internal class NeteaseHistoryReporter(context: Context, private val player: ExoPlayer,
    private val resource: () -> ResolvedPlayback?,
) : Player.Listener {
    private data class Account(val id: Long, val token: String)
    private data class Session(
        val identity: String, val account: Account, val song: NeteasePlaybackLog.Song, val startedAt: Long,
        var lastPosition: Long, var lastSample: Long, var playing: Boolean, var listened: Long = 0,
    )
    private data class Submission(val session: Session, val event: NeteasePlaybackLog.Event, val seconds: Int = 0, val complete: Boolean = false)

    private val prefs = Library(context.applicationContext).preferences
    private val handler = Handler(Looper.getMainLooper())
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outgoing = Channel<Submission>(64)
    private var reconciliation: Job? = null
    private var current: Session? = null
    @Volatile private var closed = false
    private val ticker = object : Runnable {
        override fun run() {
            if (closed) return
            onSample()
            if (current?.playing == true) handler.postDelayed(this, 500)
        }
    }

    init {
        player.addListener(this)
        worker.launch {
            for (message in outgoing) {
                val session = message.session
                val cookies = Netease.session
                if (activeAccount(cookies) != session.account) continue
                val accepted = runCatching {
                    NeteasePlaybackLog.upload(session.song, message.event, message.seconds, message.complete, cookies)
                }.isSuccess
                if (accepted && !closed && activeAccount() == session.account) {
                    reconciliation?.cancel()
                    reconciliation = launch { reconcile(session) }
                }
            }
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        onSample()
        handler.removeCallbacks(ticker)
        if (current?.playing == true) handler.postDelayed(ticker, 500)
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        val session = current ?: return
        if (oldPosition.mediaItem?.mediaId == session.identity) sample(session, oldPosition.positionMs)
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
            oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
            finish(reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        } else {
            session.lastPosition = newPosition.positionMs
            session.lastSample = SystemClock.elapsedRealtime()
        }
    }

    private fun onSample() {
        val item = player.currentMediaItem
        val account = activeAccount()
        val origin = resource()?.takeIf { it.origin.track.playbackProvider == MusicProvider.Netease &&
            it.account == account?.id?.toString() }?.origin
        if (current != null && (current?.account != account || current?.identity != item?.mediaId ||
                origin != null && origin.track.id != current?.song?.id?.toString() ||
                player.playbackState == Player.STATE_READY && player.isPlaying && origin == null)) finish(false)
        if (player.playbackState == Player.STATE_ENDED) {
            current?.let { sample(it, player.currentPosition) }
            finish(true)
            return
        }
        if (account == null || item == null) return
        val previous = current
        if (previous != null) {
            sample(previous, player.currentPosition)
            previous.playing = player.isPlaying
            return
        }
        if (!player.isPlaying) return
        val track = origin?.track ?: return
        val id = track.id.toLongOrNull()?.takeIf { it > 0 } ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: track.duration
        val audio = PlaybackAudioFacts.get("netease/" + account.id, id.toString())
        val served = PlayerQuality.state.value.takeIf { it.item == item.playbackResourceId() }?.served
        val rate = served?.bitrate ?: audio?.bitrate ?: player.audioFormat?.bitrate?.takeIf { it > 0 }
        val source = item.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID)?.takeIf { it > 0 && track.id == item.mediaId }
            ?: track.albumId ?: 0
        val song = NeteasePlaybackLog.Song(id, source, (duration / 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            served?.quality ?: audio?.quality, track.fee, rate?.div(1000))
        val session = Session(item.mediaId, account, song, System.currentTimeMillis(), player.currentPosition,
            SystemClock.elapsedRealtime(), true)
        current = session
        outgoing.trySend(Submission(session, NeteasePlaybackLog.Event.Start))
    }

    private fun sample(session: Session, position: Long) {
        val now = SystemClock.elapsedRealtime()
        if (session.playing) {
            val elapsed = (now - session.lastSample).coerceAtLeast(0)
            val ceiling = (elapsed * player.playbackParameters.speed).toLong() + 250
            session.listened += (position - session.lastPosition).coerceIn(0, ceiling)
        }
        session.lastSample = now
        session.lastPosition = position
    }

    private fun finish(natural: Boolean) {
        val session = current ?: return
        current = null
        val seconds = (session.listened / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (seconds > 0 && activeAccount() == session.account) {
            outgoing.trySend(Submission(session, NeteasePlaybackLog.Event.Finish, seconds, natural))
        }
    }

    private suspend fun reconcile(session: Session) {
        var confirmed = false
        for (seconds in listOf(3L, 12L, 30L, 75L, 60L)) {
            delay(seconds * 1000)
            val cookies = Netease.session
            if (activeAccount(cookies) != session.account || closed) return
            if (!confirmed) {
                confirmed = runCatching { NeteaseListening.entries(ListeningPeriod.Recent, session.account.id, cookies) }
                    .getOrDefault(emptyList()).any {
                        it.track.id == session.song.id.toString() && (it.playedAtMillis ?: 0) >= session.startedAt / 1000 * 1000
                    }
            }
            if (confirmed && activeAccount() == session.account) {
                prefs.edit().putLong(NETEASE_HISTORY_REVISION, System.currentTimeMillis()).apply()
            }
        }
    }

    fun close() {
        closed = true
        handler.removeCallbacks(ticker)
        player.removeListener(this)
        current?.let { sample(it, player.currentPosition) }
        finish(false)
        reconciliation?.cancel()
        outgoing.close()
    }

    private fun activeAccount(cookies: Map<String, String> = Netease.session): Account? {
        val id = Netease.activeAccountID ?: return null
        val token = cookies["MUSIC_U"]?.takeIf(String::isNotBlank) ?: return null
        return Account(id, token)
    }
}
