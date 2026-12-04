package org.feoearth.coda

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject

private const val NETEASE_SCHEME = "coda-netease"
private const val QQ_SCHEME = "coda-qq"
private const val QISHUI_SCHEME = "coda-qishui"
private const val KUGOU_SCHEME = "coda-kugou"
private const val BODIAN_SCHEME = "coda-bodian"
private const val ATTEMPT_KEY = "coda-attempt"
private val platformSchemes = setOf(NETEASE_SCHEME, QQ_SCHEME, QISHUI_SCHEME, KUGOU_SCHEME, BODIAN_SCHEME)
private const val TRACK_KEY = "coda.track"
internal const val PREVIEW_KEY = "coda.preview"
private const val LIBRARY_ROOT = "coda.library"
internal const val SLEEP_TIMER = "coda.sleep.timer"
internal const val MIX_AUDIO = "coda.audio.mix"

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal fun Track.mediaItem(): MediaItem = mediaItem(PlaybackAttempt.Official)

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal fun Track.mediaItemFrom(source: Long): MediaItem = mediaItem(PlaybackAttempt.Official, source)

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private fun Track.mediaItem(attempt: PlaybackAttempt, playbackSource: Long = 0): MediaItem {
    val originalUri = when {
        localUri != null -> Uri.parse(localUri)
        id.startsWith("qq:") -> Uri.Builder().scheme(QQ_SCHEME).authority("song").appendPath(id.removePrefix("qq:"))
            .apply { mediaMid?.let { appendQueryParameter("mediaMid", it) } }.build()
        id.startsWith("bodian:") -> Uri.Builder().scheme(BODIAN_SCHEME).authority("song")
            .appendPath(id.removePrefix("bodian:"))
            .apply { providerToken?.let { appendQueryParameter("freeSign", it) } }.build()
        id.startsWith("kugou:") -> Uri.Builder().scheme(KUGOU_SCHEME).authority("song")
            .appendPath(id.removePrefix("kugou:")).apply {
                mediaMid?.let { appendQueryParameter("albumAudio", it) }
                providerToken?.let { appendQueryParameter("album", it) }
            }.build()
        id.startsWith("qishui:") -> Uri.parse("$QISHUI_SCHEME://song/${id.removePrefix("qishui:")}")
        else -> Uri.parse("$NETEASE_SCHEME://song/$id")
    }
    val source = if (attempt == PlaybackAttempt.Official) originalUri
    else originalUri.buildUpon().appendQueryParameter(ATTEMPT_KEY, attempt.name).build()
    val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
        .setIsPlayable(true).setIsBrowsable(false)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setArtworkUri(artwork?.let(Uri::parse))
        .setExtras(Bundle().apply {
            putString(TRACK_KEY, toJson().toString())
            putBoolean(PREVIEW_KEY, attempt == PlaybackAttempt.Preview)
            putLong(PLAYBACK_SOURCE_ID, playbackSource)
        })
        .build()
    return MediaItem.Builder().setMediaId(id).setUri(source).setMediaMetadata(metadata).setCustomCacheKey(toJson().toString()).build()
}

private fun Uri.playbackAttempt(): PlaybackAttempt {
    val name = getQueryParameter(ATTEMPT_KEY)
    return PlaybackAttempt.entries.firstOrNull { it.name == name } ?: PlaybackAttempt.Official
}

internal fun MediaItem.track(): Track? = mediaMetadata.extras?.getString(TRACK_KEY)
    ?.let { runCatching { Track.fromJson(JSONObject(it)) }.getOrNull() }

internal class Library(context: Context) {
    val preferences = context.getSharedPreferences("coda", Context.MODE_PRIVATE)

    fun tracks(key: String): List<Track> {
        val json = runCatching { JSONArray(preferences.getString(key, "[]")) }.getOrNull() ?: return emptyList()
        return (0 until json.length()).mapNotNull { index ->
            runCatching { Track.fromJson(json.getJSONObject(index)) }.getOrNull()
        }
    }

    fun update(key: String, tracks: List<Track>) {
        preferences.edit().putString(key, tracks.encoded()).apply()
    }

    companion object {
        const val FAVORITES = "favorites"
        const val LOCAL = "local"
        const val HISTORY = "history"
    }
}

private fun List<Track>.encoded() = JSONArray(map { it.toJson() }).toString()

@UnstableApi
class PlaybackService : MediaLibraryService() {
    private lateinit var player: ExoPlayer
    private var historyReporter: NeteaseHistoryReporter? = null
    private lateinit var library: Library
    private var session: MediaLibrarySession? = null
    private val handler = Handler(Looper.getMainLooper())
    private val sleepAction = Runnable {
        player.pause()
        library.preferences.edit().remove("sleep-deadline").apply()
    }

    override fun onCreate() {
        super.onCreate()
        library = Library(this)
        val vault = AccountVault(this)
        Netease.configure(this)
        QQMusic.configure(this)
        val device = library.preferences.getString("bodian-device", null) ?: Bodian.deviceID.also {
            library.preferences.edit().putString("bodian-device", it).commit()
        }
        Bodian.deviceID = device
        Bodian.credentials = vault.providerSession(MusicProvider.Bodian)
        Kugou.mid = library.preferences.getString("kugou-mid", null) ?: Kugou.mid.also {
            library.preferences.edit().putString("kugou-mid", it).commit()
        }
        Kugou.credentials = vault.providerSession(MusicProvider.Kugou)
        Qishui.credentials = vault.providerSession(MusicProvider.Qishui)
        QQMusic.credentials = vault.providerSession(MusicProvider.QQ)
        Netease.session = vault.load()
        Netease.activeAccountID = vault.profile()?.id
        val lx = LxSource(this)
        val qishuiAudio = QishuiAudioCache(cacheDir)
        val audioCache = StreamingAudioCache.obtain(this)
        val http = OkHttpDataSource.Factory(LxSource.mediaHttpClient).setUserAgent("Coda Android")
        val source = ResolvingDataSource.Factory(audioCache.factory(DefaultDataSource.Factory(this, http))) { request ->
            val attempt = if (request.uri.scheme in platformSchemes) request.uri.playbackAttempt()
            else PlaybackAttempt.Official
            val quality = AudioQuality.fromWire(library.preferences.getString("audio-quality", null))
            val highest = library.preferences.getBoolean("always-highest-quality", false)
            if (attempt == PlaybackAttempt.Preview) {
                val id = request.uri.lastPathSegment?.toLongOrNull() ?: throw TrackUnavailable()
                request.withUri(Uri.parse(Netease.preview(id).toASCIIString()))
                    .withAdditionalHeaders(mapOf("Referer" to "https://music.163.com/"))
            } else if (attempt == PlaybackAttempt.Official || attempt == PlaybackAttempt.Refresh) {
                val allowOffline = attempt == PlaybackAttempt.Official
                when (request.uri.scheme) {
                    NETEASE_SCHEME -> {
                        val id = request.uri.lastPathSegment?.toLongOrNull() ?: throw TrackUnavailable()
                        val local = Netease.activeAccountID?.takeIf { allowOffline }?.let {
                            OfflineLibrary(this).playableFile(it.toString(), id.toString())
                        }
                        if (local != null) request.withUri(Uri.fromFile(local))
                        else {
                            val scope = "netease/" + (Netease.activeAccountID ?: "guest")
                            val cached = if (allowOffline) audioCache.readComplete(request, scope, id.toString(), quality, highest) else null
                            val input = cached ?: run {
                                val audio = PlaybackAudioFacts.take(scope, id.toString(), quality, highest)
                                    ?: Netease.audioResource(id, quality, highest)
                                PlaybackAudioFacts.set(scope, id.toString(), audio)
                                audioCache.remember(request, scope, id.toString(), quality, highest, audio)
                            }
                            input.withAdditionalHeaders(mapOf("Referer" to "https://music.163.com/"))
                        }
                    }
                    QQ_SCHEME -> {
                        val mid = request.uri.lastPathSegment ?: throw TrackUnavailable()
                        val scope = "qq/" + (QQMusic.credentials["uin"] ?: "guest")
                        val cached = if (allowOffline) audioCache.readComplete(request, scope, mid, quality, highest) else null
                        val input = cached ?: run {
                            val failed = PlaybackAudioFacts.get(scope, mid)?.tierCode.takeUnless { allowOffline }
                            if (!allowOffline) QQPlayback.clear()
                            val audio = PlaybackAudioFacts.take(scope, mid, quality, highest)
                                ?: QQPlayback.resolve(mid, request.uri.getQueryParameter("mediaMid"),
                                    if (highest) AudioQuality.HiRes else quality, afterFailure = failed)
                            PlaybackAudioFacts.set(scope, mid, audio)
                            audioCache.remember(request, scope, mid, quality, highest, audio)
                        }
                        input.withAdditionalHeaders(mapOf("Referer" to "https://y.qq.com/"))
                    }
                    BODIAN_SCHEME -> {
                        val id = request.uri.lastPathSegment ?: throw TrackUnavailable()
                        request.withUri(Uri.parse(Bodian.stream(id, request.uri.getQueryParameter("freeSign"), quality).toASCIIString()))
                            .withAdditionalHeaders(mapOf("Referer" to "https://bodian-oia.kuwo.cn/"))
                    }
                    KUGOU_SCHEME -> {
                        val hash = request.uri.lastPathSegment ?: throw TrackUnavailable()
                        if (!hash.matches(Regex("[0-9a-f]{32}"))) throw TrackUnavailable()
                        val local = Kugou.credentials["userid"]?.toLongOrNull()?.takeIf { allowOffline }?.let {
                            OfflineLibrary(this).playableFile("kugou-$it", "kugou:$hash")
                        }
                        if (local != null) request.withUri(Uri.fromFile(local)) else {
                            val target = Kugou.stream(hash, request.uri.getQueryParameter("albumAudio"),
                                request.uri.getQueryParameter("album"), quality)
                            request.withUri(Uri.parse(target.toASCIIString()))
                                .withAdditionalHeaders(mapOf("Referer" to "https://www.kugou.com/"))
                        }
                    }
                    QISHUI_SCHEME -> {
                        val id = request.uri.lastPathSegment ?: throw TrackUnavailable()
                        request.withUri(Uri.parse(Qishui.resolveStream(id, qishuiAudio::prepare).toASCIIString()))
                            .withAdditionalHeaders(mapOf("Referer" to "https://qishui.douyin.com/"))
                    }
                    else -> request
                }
            } else {
                val track = request.key?.let { runCatching { Track.fromJson(JSONObject(it)) }.getOrNull() }
                    ?: throw TrackUnavailable()
                if (attempt == PlaybackAttempt.Custom) {
                    val url = lx.stream(track) ?: throw TrackUnavailable()
                    request.withUri(Uri.parse(url.toASCIIString()))
                } else {
                    if (!library.preferences.getBoolean("alternate-streams", true)) throw TrackUnavailable()
                    val alternate = AlternatePlayback.resolve(track, checkNotNull(attempt.provider), quality)
                        ?: throw TrackUnavailable()
                    request.withUri(Uri.parse(alternate.url.toASCIIString()))
                        .withAdditionalHeaders(mapOf("Referer" to alternate.referer))
                }
            }
        }
        val mediaSource = DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(
            object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                    if (loadErrorInfo.loadEventInfo.dataSpec.uri.scheme in platformSchemes) C.TIME_UNSET
                    else super.getRetryDelayMsFor(loadErrorInfo)
            },
        )
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(PlaybackSpectrum())))
                .build()
        }
        player = ExoPlayer.Builder(this, renderers).setMediaSourceFactory(mediaSource).build()
        setAudioMix(library.preferences.getBoolean(MIX_AUDIO, false))
        library.preferences.edit().remove("sleep-deadline").apply()
        player.setHandleAudioBecomingNoisy(true)
        val pending = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaLibrarySession.Builder(this, player, SessionCallback()).setSessionActivity(pending).build()
        val tracks = library.tracks("queue")
        if (tracks.isNotEmpty()) {
            val index = library.preferences.getInt("queue-index", 0).coerceIn(tracks.indices)
            val position = library.preferences.getLong("queue-position", 0L).coerceAtLeast(0L)
            val origins = library.preferences.getString("queue-sources", "").orEmpty().split(',')
            player.setMediaItems(tracks.mapIndexed { slot, track -> track.mediaItemFrom(origins.getOrNull(slot)?.toLongOrNull() ?: 0) },
                index, position)
        }
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (error is ExoPlaybackException && error.type == ExoPlaybackException.TYPE_SOURCE) {
                    recoverPlayback(error, lx)
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                    )
                ) saveQueue()
                if (player.isPlaying && events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    val track = player.currentMediaItem?.track() ?: return
                    val history = library.tracks(Library.HISTORY)
                    if (history.firstOrNull()?.id != track.id) {
                        library.update(Library.HISTORY, (listOf(track) + history.filterNot { it.id == track.id }).take(100))
                    }
                }
            }
        })
        historyReporter = NeteaseHistoryReporter(this, player)
    }

    private fun recoverPlayback(error: ExoPlaybackException, lx: LxSource) {
        val currentIndex = player.currentMediaItemIndex
        val currentItem = player.currentMediaItem ?: return
        val timeline = player.currentTimeline
        val failedPeriod = error.mediaPeriodId?.periodUid?.let(timeline::getIndexOfPeriod) ?: C.INDEX_UNSET
        val failedIndex = if (failedPeriod == C.INDEX_UNSET) currentIndex
        else timeline.getPeriod(failedPeriod, Timeline.Period()).windowIndex
        val failedItem = player.getMediaItemAt(failedIndex)
        val track = failedItem.track() ?: return
        val uri = failedItem.localConfiguration?.uri?.takeIf { it.scheme in platformSchemes } ?: return
        val next = uri.playbackAttempt().next(
            track, unavailable = error.sourceException is TrackUnavailable,
            customEnabled = lx.enabled(),
            alternatesEnabled = library.preferences.getBoolean("alternate-streams", true),
        ) ?: return

        handler.post {
            if (player.playerError !== error || player.currentMediaItemIndex != currentIndex ||
                player.currentMediaItem !== currentItem || failedIndex >= player.mediaItemCount ||
                player.getMediaItemAt(failedIndex) !== failedItem
            ) return@post

            // Start a fresh MediaSource and resume by time. Mirrors can have different formats and byte offsets.
            val position = if (failedIndex == currentIndex && next == PlaybackAttempt.Preview) 0L
            else player.contentPosition
            val source = failedItem.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID) ?: 0
            player.replaceMediaItem(failedIndex, track.mediaItem(next, source))
            player.seekTo(currentIndex, position)
            player.prepare()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session?.takeIf { controllerInfo.isTrusted || controllerInfo.packageName == packageName }

    private fun setAudioMix(shareAudio: Boolean) {
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            !shareAudio,
        )
    }

    private inner class SessionCallback : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession, controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (controller.packageName != packageName) return super.onConnect(session, controller)
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(SLEEP_TIMER, Bundle.EMPTY)).add(SessionCommand(MIX_AUDIO, Bundle.EMPTY)).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands).build()
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (controller.packageName != packageName) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            when (command.customAction) {
                SLEEP_TIMER -> {
                    val minutes = args.getInt("minutes", -1)
                    if (minutes !in 0..180) return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    handler.removeCallbacks(sleepAction)
                    val delay = minutes.toLong() * 60_000
                    val revision = library.preferences.edit()
                    if (delay == 0L) revision.remove("sleep-deadline") else {
                        revision.putLong("sleep-deadline", SystemClock.elapsedRealtime() + delay)
                        handler.postDelayed(sleepAction, delay)
                    }
                    revision.apply()
                }
                MIX_AUDIO -> {
                    val enabled = args.getBoolean("enabled")
                    setAudioMix(enabled)
                    library.preferences.edit().putBoolean(MIX_AUDIO, enabled).apply()
                }
                else -> return super.onCustomCommand(session, controller, command, args)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = MediaItem.Builder().setMediaId(LIBRARY_ROOT)
                .setMediaMetadata(MediaMetadata.Builder().setTitle("Coda 资料库")
                    .setIsBrowsable(true).setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build())
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
            parentId: String, page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (parentId != LIBRARY_ROOT || page < 0 || pageSize <= 0) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            }
            val tracks = libraryTracks()
            val from = (page.toLong() * pageSize).coerceAtMost(tracks.size.toLong()).toInt()
            val to = (from.toLong() + pageSize).coerceAtMost(tracks.size.toLong()).toInt()
            return Futures.immediateFuture(LibraryResult.ofItemList(tracks.subList(from, to).map(Track::mediaItem), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = libraryTracks().firstOrNull { it.id == mediaId }?.mediaItem()
                ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            return Futures.immediateFuture(LibraryResult.ofItem(item, null))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val tracks = libraryTracks().associateBy(Track::id)
            return Futures.immediateFuture(mediaItems.mapNotNull { item ->
                if (controller.packageName == packageName) {
                    val track = item.track() ?: tracks[item.mediaId]
                    track?.mediaItemFrom(item.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID) ?: 0)
                } else tracks[item.mediaId]?.mediaItem()
            }.toMutableList())
        }
    }

    private fun libraryTracks() =
        (library.tracks(Library.FAVORITES) + library.tracks(Library.LOCAL)).distinctBy(Track::id)

    private fun saveQueue() {
        val items = (0 until player.mediaItemCount).mapNotNull { index ->
            val item = player.getMediaItemAt(index)
            item.track()?.let { it to (item.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID) ?: 0) }
        }
        val preview = player.currentMediaItem?.mediaMetadata?.extras?.getBoolean(PREVIEW_KEY) == true
        library.preferences.edit().putString("queue", items.map { it.first }.encoded())
            .putString("queue-sources", items.joinToString(",") { it.second.toString() })
            .putInt("queue-index", player.currentMediaItemIndex)
            .putLong("queue-position", if (preview) 0L else player.currentPosition)
            .apply()
    }

    override fun onDestroy() {
        historyReporter?.close()
        historyReporter = null
        handler.removeCallbacksAndMessages(null)
        library.preferences.edit().remove("sleep-deadline").apply()
        saveQueue()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }
}
