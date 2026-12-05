package org.feoearth.coda

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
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
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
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
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

private const val NETEASE_SCHEME = "coda-netease"
private const val QQ_SCHEME = "coda-qq"
private const val QISHUI_SCHEME = "coda-qishui"
private const val KUGOU_SCHEME = "coda-kugou"
private const val BODIAN_SCHEME = "coda-bodian"
private const val ATTEMPT_KEY = "coda-attempt"
private const val RESOURCE_KEY = "coda-resource"
private val platformSchemes = setOf(NETEASE_SCHEME, QQ_SCHEME, QISHUI_SCHEME, KUGOU_SCHEME, BODIAN_SCHEME)
private const val TRACK_KEY = "coda.track"
internal const val PREVIEW_KEY = "coda.preview"
private const val LIBRARY_ROOT = "coda.library"
internal const val SLEEP_TIMER = "coda.sleep.timer"
internal const val MIX_AUDIO = "coda.audio.mix"
internal const val SWITCH_AUDIO_QUALITY = "coda.audio.quality"

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal fun Track.mediaItem(): MediaItem = mediaItem(PlaybackAttempt.Official)

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal fun Track.mediaItemFrom(source: Long): MediaItem = mediaItem(PlaybackAttempt.Official, source)

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private fun Track.mediaItem(attempt: PlaybackAttempt, playbackSource: Long = 0): MediaItem {
    val resourceId = UUID.randomUUID().toString()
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
    val source = if (localUri != null) originalUri else originalUri.buildUpon()
        .appendQueryParameter(RESOURCE_KEY, resourceId)
        .apply { if (attempt != PlaybackAttempt.Official) appendQueryParameter(ATTEMPT_KEY, attempt.name) }
        .build()
    val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
        .setIsPlayable(true).setIsBrowsable(false)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setArtworkUri(artwork?.let(Uri::parse))
        .setExtras(Bundle().apply {
            putString(TRACK_KEY, toJson().toString())
            putBoolean(PREVIEW_KEY, attempt == PlaybackAttempt.Preview)
            putLong(PLAYBACK_SOURCE_ID, playbackSource)
            putString(RESOURCE_KEY, resourceId)
        })
        .build()
    return MediaItem.Builder().setMediaId(id).setUri(source).setMediaMetadata(metadata)
        .setCustomCacheKey(toJson().put(RESOURCE_KEY, resourceId).toString()).build()
}

private fun Uri.playbackAttempt(): PlaybackAttempt {
    val name = getQueryParameter(ATTEMPT_KEY)
    return PlaybackAttempt.entries.firstOrNull { it.name == name } ?: PlaybackAttempt.Official
}

internal fun MediaItem.track(): Track? = mediaMetadata.extras?.getString(TRACK_KEY)
    ?.let { runCatching { Track.fromJson(JSONObject(it)) }.getOrNull() }

internal fun MediaItem.playbackResourceId(): String? = mediaMetadata.extras?.getString(RESOURCE_KEY)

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
    private val spectrum = PlaybackSpectrum()
    private lateinit var player: ExoPlayer
    private var historyReporter: NeteaseHistoryReporter? = null
    private lateinit var library: Library
    private lateinit var audioCache: StreamingAudioCache
    private lateinit var qishuiAudio: QishuiAudioCache
    private lateinit var lx: LxSource
    private lateinit var routes: PlaybackRouteMonitor
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val resolved = LinkedHashMap<String, ResolvedPlayback>(32, .75f, true)
    private val prepared = LinkedHashMap<String, ResolvedPlayback>()
    private data class StreamRecovery(val rejected: RejectedAudio = RejectedAudio(), val refreshed: Boolean = false)
    private val streamRecovery = android.util.LruCache<String, StreamRecovery>(64)
    private var qualityJob: Job? = null
    private var qualityOwner: String? = null
    private var qualityReplacement: Pair<String, CompletableDeferred<Boolean>>? = null
    private var destroying = false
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
        lx = LxSource(this)
        qishuiAudio = QishuiAudioCache(cacheDir)
        audioCache = StreamingAudioCache.obtain(this)
        routes = PlaybackRouteMonitor(this, handler)
        PlayerQuality.state.value = PlaybackQualityState()
        val http = OkHttpDataSource.Factory(LxSource.mediaHttpClient).setUserAgent("Coda Android")
        val source = ResolvingDataSource.Factory(audioCache.factory(DefaultDataSource.Factory(this, http)), ::resolvePlayback)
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
            ): AudioSink = SpectrumAudioSink(DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioTrackProvider { config, attributes, sessionID ->
                    DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionID).also(routes::observe)
                }
                .build(), spectrum)
        }.setEnableDecoderFallback(true)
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
        PlaybackSpectrumSource.selectTrack(player.currentMediaItem?.track()?.id)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                PlaybackSpectrumSource.selectTrack(mediaItem?.track()?.id)
                if (mediaItem != null && reason in setOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)) {
                    restoreTrackPreference(mediaItem)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val replacement = qualityReplacement
                if (replacement != null && player.currentMediaItem?.playbackResourceId() == replacement.first) {
                    replacement.second.complete(false)
                    return
                }
                if (error is ExoPlaybackException && (error.type == ExoPlaybackException.TYPE_SOURCE || isAudioFormatError(error))) {
                    recoverPlayback(error, lx)
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_TRACKS_CHANGED, Player.EVENT_PLAYER_ERROR)) PlaybackSpectrumSource.invalidate()
                val itemId = player.currentMediaItem?.playbackResourceId()
                if (qualityReplacement == null && qualityOwner != null && itemId != qualityOwner) qualityJob?.cancel()
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_TRACKS_CHANGED, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_PLAYER_ERROR)) {
                    publishQuality()
                }
                qualityReplacement?.let { (id, completed) ->
                    if (itemId != id && itemId != qualityOwner) completed.complete(false)
                    else if (itemId == id && player.playbackState == Player.STATE_READY) {
                        val actual = PlayerQuality.state.value.served?.quality
                        val stream = synchronized(resolved) { resolved[id] }
                        completed.complete(actual == null || stream?.accepted?.contains(actual) != false)
                    }
                }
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
        playbackScope.launch {
            var previous = PlaybackOutput.current
            PlaybackOutput.updates.collect { output ->
                val gainedSurround = previous.channels < 6 && output.channels >= 6
                previous = output
                updateSpatialPlayback(output, gainedSurround)
            }
        }
    }

    private fun playbackPreference(): PlaybackPreference {
        val values = library.preferences.all
        return PlaybackPreference(AudioQuality.fromWire(values["audio-quality"] as? String), values["always-highest-quality"] == true)
    }

    private fun hasNetwork() = getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    private fun restoreTrackPreference(item: MediaItem) {
        val track = item.track()?.takeIf { it.localUri == null } ?: return
        val stream = synchronized(resolved) { resolved[item.playbackResourceId()] } ?: return
        val preferred = playbackPreference()
        val order = AudioQualityPolicy.order(track.playbackProvider, preferred.quality, preferred.highest)
        val changed = stream.preference != preferred || stream.account != PlaybackStreams.accountScope(track.playbackProvider)
        val fallenBack = stream.origin.attempt != PlaybackAttempt.Official || stream.audio.quality != order.first()
        if (!changed && (!fallenBack || !hasNetwork())) return
        handler.post {
            if (player.currentMediaItem !== item || qualityJob?.isActive == true) return@post
            val source = item.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID) ?: 0
            loadReplacement(player.currentMediaItemIndex, track.mediaItem(PlaybackAttempt.Official, source),
                player.contentPosition.coerceAtLeast(0L), player.playWhenReady)
        }
    }

    private fun updateSpatialPlayback(output: AudioOutputCapabilities, gainedSurround: Boolean) {
        if (player.playbackState != Player.STATE_READY || qualityJob?.isActive == true) return
        val item = player.currentMediaItem ?: return
        val id = item.playbackResourceId() ?: return
        val stream = synchronized(resolved) { resolved[id] } ?: return
        if (stream.origin.external || stream.origin.local || stream.origin.track.playbackProvider != MusicProvider.Netease) return
        if (stream.audio.quality == AudioQuality.Spatial &&
            stream.audio.specification?.channels?.let { it > output.channels } == true) {
            val index = player.currentMediaItemIndex
            retryQuality(index, index, item, stream, refresh = false) {
                player.playbackState == Player.STATE_READY && PlaybackOutput.current == output
            }
        } else if (gainedSurround) {
            val (quality, highest) = playbackPreference()
            if ((quality == AudioQuality.Spatial || highest) && stream.audio.quality != AudioQuality.Master) {
                switchQuality(Bundle().apply {
                    putString("item", id)
                    putString("quality", quality.wire)
                    putBoolean("highest", highest)
                })
            }
        }
    }

    private fun resolvePlayback(request: DataSpec): DataSpec {
        val document = request.key?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (request.uri.scheme !in platformSchemes) {
            if (request.uri.scheme in setOf("file", "content") && document != null) describeLocalPlayback(request, document)
            return request
        }
        val track = document?.let { runCatching { Track.fromJson(it) }.getOrNull() } ?: throw TrackUnavailable()
        val attempt = request.uri.playbackAttempt()
        val resourceId = request.uri.getQueryParameter(RESOURCE_KEY)
        val preference = playbackPreference()
        val (quality, highest) = preference
        val output = PlaybackOutput.current
        val originalScope = officialCacheScope(track)
        val supplied = synchronized(resolved) {
            prepared[resourceId] ?: resolved[resourceId]?.takeIf { it.preference == preference }
        }
        val originTrack = supplied?.origin?.track ?: attempt.provider?.let {
            if (!library.preferences.getBoolean("alternate-streams", true)) throw TrackUnavailable()
            AlternatePlayback.match(track, it) ?: throw TrackUnavailable()
        } ?: track
        val origin = supplied?.origin ?: PlaybackOrigin(originTrack, attempt)
        val sourceAccount = PlaybackStreams.accountScope(origin.track.playbackProvider)
        if (supplied != null && supplied.account != sourceAccount) throw TrackUnavailable("播放账号已切换")
        val id = track.id.substringAfter(':', track.id)
        val order = AudioQualityPolicy.order(track.playbackProvider, quality, highest)
        val recovery = resourceId?.let(streamRecovery::get)
        val allowOffline = attempt == PlaybackAttempt.Official && supplied == null
        val downloaded = if (allowOffline) {
            val offlineScope = when (track.libraryProvider) {
                MusicProvider.Netease -> Netease.activeAccountID?.toString()
                MusicProvider.Kugou -> Kugou.credentials["userid"]?.toLongOrNull()?.let { "kugou-$it" }
                else -> null
            }
            offlineScope?.let { OfflineLibrary(this).playableFile(it, track.id) }?.let { file ->
                OfficialAudioProbe.local(file.toURI(), track.duration)?.takeIf { media ->
                    media.specification?.hasDecoder() == true && media.quality in order
                }
            }
        } else null
        val cached = if (allowOffline && downloaded == null && originalScope != null)
            audioCache.readComplete(request, originalScope, id, quality, highest)?.takeIf { (_, media) ->
                media.quality in order && (media.quality != AudioQuality.Spatial ||
                    media.specification?.channels?.let { it in 1..output.channels } == true)
            } else null
        fun online(): ResolvedPlayback = PlaybackStreams.resolve(origin, quality, highest, lx, qishuiAudio, output,
            recovery?.rejected ?: RejectedAudio())
        fun fromCache(): ResolvedPlayback = requireNotNull(cached).let { (key, media) ->
            ResolvedPlayback(origin, media, cacheKey = key, accepted = order)
        }
        val localCopy = downloaded?.let { ResolvedPlayback(origin.copy(local = true), it, accepted = order) }
        val offlineCopy = localCopy ?: cached?.let { fromCache() }
        var stream = when {
            supplied != null -> supplied
            localCopy != null && localCopy.audio.quality == order.first() -> localCopy
            cached?.second?.quality == order.first() -> fromCache()
            offlineCopy != null && !hasNetwork() -> offlineCopy
            else -> {
                try {
                    online()
                } catch (error: java.io.IOException) {
                    checkAudioRequest()
                    offlineCopy ?: throw error
                }
            }
        }
        if (originalScope != officialCacheScope(track) || sourceAccount != PlaybackStreams.accountScope(origin.track.playbackProvider)) {
            throw TrackUnavailable("播放账号已切换")
        }
        val input = if (!stream.origin.external && !stream.origin.local &&
            stream.origin.attempt != PlaybackAttempt.Preview && originalScope != null && stream.cacheKey == null) {
            PlaybackAudioFacts.set(originalScope, id, stream.audio)
            val destination = audioCache.remember(request, originalScope, id, quality, highest, stream.audio)
            stream = stream.copy(cacheKey = destination.key?.takeUnless { it == request.key })
            destination
        } else request.withUri(Uri.parse(stream.audio.url.toASCIIString())).let { input ->
            stream.cacheKey?.let { input.buildUpon().setKey(it).build() } ?: input
        }
        if (resourceId != null) rememberResolved(resourceId, stream.copy(account = sourceAccount,
            preference = stream.preference ?: preference))
        return stream.referer?.let { input.withAdditionalHeaders(mapOf("Referer" to it)) } ?: input
    }

    private fun describeLocalPlayback(request: DataSpec, document: JSONObject) {
        val id = document.string(RESOURCE_KEY) ?: return
        if (synchronized(resolved) { resolved.containsKey(id) }) return
        val track = runCatching { Track.fromJson(document) }.getOrNull() ?: return
        val url = runCatching { URI(request.uri.toString()) }.getOrNull() ?: return
        val bytes = runCatching {
            contentResolver.openAssetFileDescriptor(request.uri, "r")?.use { it.length.takeIf { length -> length > 0 } }
        }.getOrNull()
        rememberResolved(id, ResolvedPlayback(PlaybackOrigin(track, local = true), OfficialAudio(url, null, bytes)))
    }

    private fun rememberResolved(id: String, stream: ResolvedPlayback) = synchronized(resolved) {
        resolved[id] = stream
        while (resolved.size > 64) resolved.remove(resolved.keys.first())
        Unit
    }

    private fun officialCacheScope(track: Track): String? = when (track.playbackProvider) {
        MusicProvider.Netease -> "netease/" + (Netease.activeAccountID ?: "guest")
        MusicProvider.QQ -> "qq/" + (PlaybackStreams.accountScope(MusicProvider.QQ) ?: "guest")
        else -> null
    }

    private fun publishQuality() {
        val item = player.currentMediaItem
        val id = item?.playbackResourceId()
        val track = item?.track()
        val current = PlayerQuality.state.value
        var snapshot = if (current.item != id || current.trackId != track?.id) current.loading(id, track?.id) else current
        if (id != null && track != null && player.playbackState == Player.STATE_READY) {
            val stream = synchronized(resolved) { resolved[id] }
            val origin = stream?.origin ?: PlaybackOrigin(track, local = track.localUri != null)
            val group = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            val format = group?.let { row -> (0 until row.length).firstOrNull(row::isTrackSelected)?.let(row::getTrackFormat) }
            if (format != null) {
                val bitDepth = when (format.pcmEncoding) {
                    C.ENCODING_PCM_8BIT -> 8
                    C.ENCODING_PCM_16BIT -> 16
                    C.ENCODING_PCM_24BIT -> 24
                    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
                    else -> 0
                }
                val losslessHeader = format.initializationData.firstNotNullOfOrNull { AudioHeader.specification(it)?.takeIf(AudioSpecification::lossless) }
                val duration = player.duration.takeIf { it > 0 } ?: track.duration
                val option = decodedQuality(stream?.audio, format.sampleMimeType,
                    format.sampleRate, losslessHeader?.bitsPerSample ?: bitDepth, format.bitrate, duration, format.channelCount)
                snapshot = snapshot.resolved(origin, option)
                if (option != null && stream?.accepted?.contains(option.quality) == false && qualityOwner == null) {
                    val index = player.currentMediaItemIndex
                    retryQuality(index, index, requireNotNull(item), stream, refresh = false) { player.playbackState == Player.STATE_READY }
                }
            } else if (stream?.audio?.verified == true) {
                snapshot = snapshot.resolved(origin, stream.audio.quality?.let {
                    DetectedQuality(it, stream.audio.bitrate, stream.audio.estimatedBitrate)
                })
            }
        }
        PlayerQuality.state.value = snapshot.copy(switching = id != null && (qualityOwner == id || qualityReplacement?.first == id))
    }

    private fun switchQuality(args: Bundle): ListenableFuture<SessionResult> {
        if (qualityJob?.isActive == true) return Futures.immediateFuture(qualityResult())
        val oldItem = player.currentMediaItem ?: return Futures.immediateFuture(qualityResult())
        val itemId = oldItem.playbackResourceId() ?: return Futures.immediateFuture(qualityResult())
        if (args.getString("item") != itemId) return Futures.immediateFuture(qualityResult())
        val track = oldItem.track() ?: return Futures.immediateFuture(qualityResult())
        val oldStream = synchronized(resolved) { resolved[itemId] }
        val origin = oldStream?.origin ?: PlaybackOrigin(track, local = track.localUri != null)
        if (player.playbackState != Player.STATE_READY || origin.local) {
            return Futures.immediateFuture(qualityResult("音质偏好已保存，下次载入时生效"))
        }
        val quality = AudioQuality.fromWire(args.getString("quality"))
        val highest = args.getBoolean("highest")
        val oldQuality = PlayerQuality.state.value.served?.quality
        val result = SettableFuture.create<SessionResult>()
        qualityOwner = itemId
        publishQuality()
        qualityJob = playbackScope.launch {
            var newId: String? = null
            var resumeAt = 0L
            var notice: String? = null
            try {
                val account = PlaybackStreams.accountScope(origin.track.playbackProvider)
                val source = oldItem.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID) ?: 0
                val target = if (origin.attempt == PlaybackAttempt.Preview) origin.copy(attempt = PlaybackAttempt.Official) else origin
                var rejected = RejectedAudio()
                val started = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - started < 45_000L && rejected.variants.size < 16) {
                    val prior = newId ?: itemId
                    val replacement = runInterruptible(Dispatchers.IO) {
                        PlaybackStreams.resolve(target, quality, highest, lx, qishuiAudio, rejected = rejected)
                    }.copy(account = account, preference = PlaybackPreference(quality, highest))
                    if (player.currentMediaItem?.playbackResourceId() != prior ||
                        account != PlaybackStreams.accountScope(origin.track.playbackProvider)) return@launch

                    val actual = replacement.audio.quality
                    val unchanged = actual == oldQuality && actual != null && oldStream?.audio?.fileId != null &&
                        oldStream.audio.fileId == replacement.audio.fileId && replacement.origin.attempt == origin.attempt
                    if (newId == null && unchanged) {
                        notice = downgradedQuality(actual, quality, highest)
                        return@launch
                    }
                    val newItem = track.mediaItem(replacement.origin.attempt, source)
                    val id = requireNotNull(newItem.playbackResourceId())
                    if (newId == null) resumeAt = player.contentPosition.coerceAtLeast(0)
                    val index = player.currentMediaItemIndex
                    val playWhenReady = player.playWhenReady
                    val complete = CompletableDeferred<Boolean>()
                    qualityReplacement = id to complete
                    newId = id
                    rememberPrepared(id, replacement)
                    player.stop()
                    loadReplacement(index, newItem, resumeAt, playWhenReady)
                    publishQuality()
                    if (withTimeoutOrNull(12_000) { complete.await() } == true) {
                        notice = downgradedQuality(PlayerQuality.state.value.served?.quality ?: actual, quality, highest)
                        newId = null
                        return@launch
                    }
                    if (player.currentMediaItem?.playbackResourceId() != id) return@launch
                    val updated = rejected.without(replacement.audio)
                    if (updated == rejected) break
                    rejected = updated
                }
                notice = "切换音质失败，继续原音质播放"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = if (origin.external) "当前音源暂不支持此音质，继续原音质播放"
                    else "当前歌曲或账号暂不支持此音质，继续原音质播放"
            } finally {
                qualityReplacement = null
                if (!destroying && newId != null && player.currentMediaItem?.playbackResourceId() == newId) {
                    oldStream?.let { rememberPrepared(itemId, it) }
                    val index = player.currentMediaItemIndex
                    val playWhenReady = player.playWhenReady
                    player.stop()
                    loadReplacement(index, oldItem, resumeAt, playWhenReady)
                }
                qualityOwner = null
                if (!destroying) publishQuality()
                result.set(qualityResult(notice))
            }
        }
        return result
    }

    private fun rememberPrepared(id: String, stream: ResolvedPlayback) = synchronized(resolved) {
        prepared[id] = stream
        while (prepared.size > 8) prepared.remove(prepared.keys.first())
        Unit
    }

    private fun loadReplacement(index: Int, item: MediaItem, position: Long, playWhenReady: Boolean) {
        player.replaceMediaItem(index, item)
        player.seekTo(index, position)
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    private fun qualityResult(notice: String? = null): SessionResult = SessionResult(SessionResult.RESULT_SUCCESS,
        Bundle().apply { notice?.let { putString("notice", it) } })

    private fun downgradedQuality(actual: AudioQuality?, requested: AudioQuality, highest: Boolean): String? =
        if (actual != null && actual.preferenceGroup != requested.preferenceGroup && !highest) "当前可播放音质为${actual.label}" else null

    private fun isAudioFormatError(error: ExoPlaybackException): Boolean = when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> true
        else -> false
    }

    private fun retryQuality(
        currentIndex: Int, failedIndex: Int, item: MediaItem, stream: ResolvedPlayback, refresh: Boolean,
        stillCurrent: () -> Boolean,
    ): Boolean {
        val track = item.track() ?: return false
        val id = item.playbackResourceId() ?: return false
        if (track.localUri != null || stream.audio.preview) return false
        val previous = streamRecovery.get(id) ?: StreamRecovery()
        val retryAddress = refresh && !previous.refreshed
        val rejected = if (retryAddress || stream.origin.local) previous.rejected else previous.rejected.without(stream.audio)
        if ((previous.refreshed && rejected == previous.rejected && !retryAddress) || rejected.variants.size > 16) return false
        val next = when (stream.origin.attempt) {
            PlaybackAttempt.Official -> PlaybackAttempt.Refresh
            else -> stream.origin.attempt
        }
        handler.post {
            if (!stillCurrent() || failedIndex !in 0 until player.mediaItemCount || player.getMediaItemAt(failedIndex) !== item) {
                return@post
            }
            if (retryAddress && stream.origin.track.playbackProvider == MusicProvider.QQ) QQPlayback.clear()
            val replacement = track.mediaItem(next, item.mediaMetadata.extras?.getLong(PLAYBACK_SOURCE_ID) ?: 0)
            streamRecovery.put(requireNotNull(replacement.playbackResourceId()), StreamRecovery(rejected, refreshed = true))
            val position = player.contentPosition.coerceAtLeast(0)
            player.replaceMediaItem(failedIndex, replacement)
            player.seekTo(currentIndex, position)
            player.prepare()
        }
        return true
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
        fun stillCurrent() = player.playerError === error && player.currentMediaItemIndex == currentIndex &&
            player.currentMediaItem === currentItem && failedIndex in 0 until player.mediaItemCount &&
            player.getMediaItemAt(failedIndex) === failedItem
        val sourceException = error.takeIf { it.type == ExoPlaybackException.TYPE_SOURCE }?.sourceException
        val stream = synchronized(resolved) { resolved[failedItem.playbackResourceId()] }
        if (stream != null && retryQuality(currentIndex, failedIndex, failedItem, stream,
                refresh = !isAudioFormatError(error), stillCurrent = ::stillCurrent)) return

        val next = uri.playbackAttempt().next(
            track, unavailable = sourceException is TrackUnavailable,
            customEnabled = lx.enabled(),
            alternatesEnabled = library.preferences.getBoolean("alternate-streams", true),
        ) ?: return
        handler.post {
            if (!stillCurrent()) return@post
            // The next source can have a different format and byte offsets.
            val position = if (failedIndex == currentIndex && next == PlaybackAttempt.Preview) 0L else player.contentPosition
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
                .add(SessionCommand(SLEEP_TIMER, Bundle.EMPTY)).add(SessionCommand(MIX_AUDIO, Bundle.EMPTY))
                .add(SessionCommand(SWITCH_AUDIO_QUALITY, Bundle.EMPTY)).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands).build()
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (controller.packageName != packageName) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            when (command.customAction) {
                SWITCH_AUDIO_QUALITY -> return switchQuality(args)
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
        destroying = true
        playbackScope.cancel()
        routes.close()
        PlayerQuality.state.value = PlaybackQualityState()
        historyReporter?.close()
        historyReporter = null
        handler.removeCallbacksAndMessages(null)
        library.preferences.edit().remove("sleep-deadline").apply()
        saveQueue()
        session?.release()
        session = null
        player.release()
        spectrum.close()
        super.onDestroy()
    }
}
