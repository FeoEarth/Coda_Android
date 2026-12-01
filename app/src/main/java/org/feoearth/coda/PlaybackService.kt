package org.feoearth.coda

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject

private const val NETEASE_SCHEME = "coda-netease"
private const val QQ_SCHEME = "coda-qq"
private const val TRACK_KEY = "coda.track"
private const val LIBRARY_ROOT = "coda.library"

internal fun Track.mediaItem(): MediaItem {
    val source = when {
        localUri != null -> Uri.parse(localUri)
        id.startsWith("qq:") -> Uri.Builder().scheme(QQ_SCHEME).authority("song").appendPath(id.removePrefix("qq:"))
            .apply { mediaMid?.let { appendQueryParameter("mediaMid", it) } }.build()
        else -> Uri.parse("$NETEASE_SCHEME://song/$id")
    }
    val metadata = MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
        .setIsPlayable(true).setIsBrowsable(false)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setArtworkUri(artwork?.let(Uri::parse))
        .setExtras(Bundle().apply { putString(TRACK_KEY, toJson().toString()) })
        .build()
    return MediaItem.Builder().setMediaId(id).setUri(source).setMediaMetadata(metadata).build()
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
    }
}

private fun List<Track>.encoded() = JSONArray(map { it.toJson() }).toString()

@UnstableApi
class PlaybackService : MediaLibraryService() {
    private lateinit var player: ExoPlayer
    private lateinit var library: Library
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        library = Library(this)
        val vault = AccountVault(this)
        Netease.session = vault.load()
        Netease.activeAccountID = vault.profile()?.id
        val http = DefaultHttpDataSource.Factory().setUserAgent("Coda Android")
        val source = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http)) { request ->
            when (request.uri.scheme) {
                NETEASE_SCHEME -> {
                    val id = request.uri.lastPathSegment?.toLongOrNull() ?: throw TrackUnavailable()
                    val local = Netease.activeAccountID?.let { OfflineLibrary(this).playableFile(it, id) }
                    if (local != null) request.withUri(Uri.fromFile(local))
                    else request.withUri(Uri.parse(Netease.stream(id).toASCIIString()))
                        .withAdditionalHeaders(mapOf("Referer" to "https://music.163.com/"))
                }
                QQ_SCHEME -> {
                    val mid = request.uri.lastPathSegment ?: throw TrackUnavailable()
                    request.withUri(Uri.parse(QQMusic.stream(mid, request.uri.getQueryParameter("mediaMid")).toASCIIString()))
                        .withAdditionalHeaders(mapOf("Referer" to "https://y.qq.com/"))
                }
                else -> request
            }
        }
        val mediaSource = DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(
            object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                    if (loadErrorInfo.exception is TrackUnavailable) C.TIME_UNSET
                    else super.getRetryDelayMsFor(loadErrorInfo)
            },
        )
        player = ExoPlayer.Builder(this).setMediaSourceFactory(mediaSource).build()
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            true,
        )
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
            player.setMediaItems(tracks.map(Track::mediaItem), index, position)
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                    )
                ) saveQueue()
            }
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session?.takeIf { controllerInfo.isTrusted || controllerInfo.packageName == packageName }

    private inner class SessionCallback : MediaLibrarySession.Callback {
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
                (if (controller.packageName == packageName) item.track() ?: tracks[item.mediaId]
                else tracks[item.mediaId])?.mediaItem()
            }.toMutableList())
        }
    }

    private fun libraryTracks() =
        (library.tracks(Library.FAVORITES) + library.tracks(Library.LOCAL)).distinctBy(Track::id)

    private fun saveQueue() {
        val tracks = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track() }
        library.preferences.edit().putString("queue", tracks.encoded())
            .putInt("queue-index", player.currentMediaItemIndex)
            .putLong("queue-position", player.currentPosition)
            .apply()
    }

    override fun onDestroy() {
        saveQueue()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }
}
