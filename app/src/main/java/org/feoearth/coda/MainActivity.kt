package org.feoearth.coda

import android.content.ComponentName
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor

class MainActivity : ComponentActivity() {
    private val model by viewModels<CodaModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        acceptMediaSearch(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFFFA5AC), onPrimary = Color(0xFF541724),
                background = Color(0xFF141115), surface = Color(0xFF201A21),
                surfaceVariant = Color(0xFF302631), onSurface = Color(0xFFF8EFF6),
                secondaryContainer = Color(0xFF492F3A), onSecondaryContainer = Color(0xFFFFDAE2),
            )) { CodaScreen(model) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptMediaSearch(intent)
    }

    private fun acceptMediaSearch(intent: Intent) {
        if (intent.action != android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.getStringExtra(android.app.SearchManager.QUERY)?.take(250) ?: return
        model.search(query, CatalogKind.Songs)
    }
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class CodaModel(private val app: android.app.Application) : AndroidViewModel(app) {
    private val library = Library(app)
    private val vault = AccountVault(app)
    private val offline = OfflineLibrary(app)
    private val work = WorkManager.getInstance(app)
    private val controllerFuture = MediaController.Builder(
        app, SessionToken(app, ComponentName(app, PlaybackService::class.java)),
    ).buildAsync()
    private var searchJob: Job? = null
    private var lyricJob: Job? = null
    private var chartJob: Job? = null
    private var accountJob: Job? = null
    private var collectionJob: Job? = null
    private var lyricTrack: String? = null

    private var controller: MediaController? = null
    var downloaded by mutableStateOf<List<Track>>(emptyList())
        private set
    var downloads by mutableStateOf<Map<String, WorkInfo>>(emptyMap())
        private set
    var account by mutableStateOf<NeteaseAccount?>(null)
        private set
    var cloudPlaylists by mutableStateOf<List<CatalogEntry>>(emptyList())
        private set
    var loginUrl by mutableStateOf<String?>(null)
        private set
    var accountStatus by mutableStateOf<String?>(null)
        private set
    var loginWorking by mutableStateOf(false)
        private set
    var results by mutableStateOf<List<Track>>(emptyList())
        private set
    var entries by mutableStateOf<List<CatalogEntry>>(emptyList())
        private set
    var charts by mutableStateOf<List<CatalogEntry>>(emptyList())
        private set
    var chartError by mutableStateOf(false)
        private set
    var loadingCharts by mutableStateOf(false)
        private set
    var collection by mutableStateOf<CatalogEntry?>(null)
        private set
    var collectionTracks by mutableStateOf<List<Track>>(emptyList())
        private set
    var collectionError by mutableStateOf(false)
        private set
    var loadingCollection by mutableStateOf(false)
        private set
    var favorites by mutableStateOf(library.tracks(Library.FAVORITES))
        private set
    var local by mutableStateOf(library.tracks(Library.LOCAL))
        private set
    var current by mutableStateOf<Track?>(null)
        private set
    var queue by mutableStateOf<List<Track>>(emptyList())
        private set
    var queueIndex by mutableStateOf(-1)
        private set
    var playing by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var position by mutableStateOf(0L)
        private set
    var duration by mutableStateOf(0L)
        private set
    var repeatMode by mutableStateOf(Player.REPEAT_MODE_OFF)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var lyrics by mutableStateOf<List<LyricLine>>(emptyList())
        private set
    var loadingLyrics by mutableStateOf(false)
        private set
    var lyricsError by mutableStateOf<String?>(null)
        private set
    var searching by mutableStateOf(false)
        private set
    var submitted by mutableStateOf("")
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    var playbackError by mutableStateOf<String?>(null)
        private set
    var libraryError by mutableStateOf<String?>(null)
        private set

    init {
        refreshAccount()
        viewModelScope.launch {
            work.getWorkInfosByTagFlow(AudioDownloadWorker.TAG).collect { records ->
                updateDownloads(records)
            }
        }
        controllerFuture.addListener({
            runCatching { controllerFuture.get() }.onSuccess { connected ->
                controller = connected
                connected.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        updatePlayer(player)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val unavailable = generateSequence<Throwable>(error) { it.cause }.any { it is TrackUnavailable }
                        playbackError = if (unavailable) "当前平台未提供这首歌的完整音频"
                        else "播放失败，请检查网络或本地文件后重试"
                    }
                })
                updatePlayer(connected)
            }.onFailure { playbackError = "无法连接播放器" }
        }, Executor { command -> android.os.Handler(android.os.Looper.getMainLooper()).post(command) })
    }

    private fun updatePlayer(player: Player) {
        current = player.currentMediaItem?.track()
        queueIndex = if (player.mediaItemCount > 0) player.currentMediaItemIndex else -1
        queue = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track() }
        playing = player.isPlaying
        buffering = player.playbackState == Player.STATE_BUFFERING
        repeatMode = player.repeatMode
        shuffle = player.shuffleModeEnabled
        if (player.playerError == null) playbackError = null
        updatePosition()
    }

    fun updatePosition() {
        val player = controller ?: return
        position = player.currentPosition.coerceAtLeast(0)
        duration = player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
    }

    fun search(raw: String, kind: CatalogKind, qq: Boolean = false) {
        val keyword = raw.trim()
        if (keyword.isEmpty()) return
        searchJob?.cancel()
        submitted = keyword
        results = emptyList()
        entries = emptyList()
        searchError = null
        searching = true
        searchJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (qq) CatalogResults(tracks = QQMusic.search(keyword)) else Netease.search(keyword, kind)
                }
                results = result.tracks
                entries = result.entries
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                searchError = error.localizedMessage ?: "搜索失败，请重试"
            } finally {
                if (isActive) searching = false
            }
        }
    }

    private fun refreshAccount() {
        accountJob?.cancel()
        accountJob = viewModelScope.launch {
            try {
                val cookies = withContext(Dispatchers.IO) { vault.load() }
                if (cookies.isNotEmpty()) {
                    Netease.session = cookies
                    val cached = withContext(Dispatchers.IO) { vault.profile() }
                    if (cached != null) activateProfile(cached)
                    val profile = withContext(Dispatchers.IO) { Netease.account(cookies) }
                    if (profile != null) {
                        if (profile != cached) vault.store(cookies, profile)
                        showProfile(profile)
                    }
                    else {
                        account = null
                        cloudPlaylists = emptyList()
                        Netease.activeAccountID = null
                        downloaded = emptyList()
                        downloads = emptyMap()
                        accountStatus = "登录已失效，请重新扫码"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountStatus = "账号资料加载失败"
            }
        }
    }

    fun startLogin() {
        accountJob?.cancel()
        loginUrl = null
        loginWorking = true
        accountStatus = "正在生成二维码"
        accountJob = viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { Netease.qrKey() }
                loginUrl = Netease.qrUrl(key)
                accountStatus = "请用网易云音乐 App 扫码"
                val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    val poll = withContext(Dispatchers.IO) { Netease.pollLogin(key) }
                    when (poll.code) {
                        800 -> break
                        802 -> accountStatus = "请在网易云音乐 App 内确认"
                        803 -> {
                            val profile = withContext(Dispatchers.IO) { Netease.account(poll.cookies) }
                                ?: error("登录凭证未通过校验")
                            vault.store(poll.cookies, profile)
                            Netease.session = poll.cookies
                            loginUrl = null
                            runCatching { showProfile(profile) }.onFailure { error ->
                                if (error is CancellationException) throw error
                                accountStatus = "已登录，云端歌单加载失败"
                            }
                            return@launch
                        }
                    }
                    delay(2_000)
                }
                loginUrl = null
                accountStatus = "二维码已过期，请重新生成"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                loginUrl = null
                accountStatus = "扫码登录失败，请重试"
            } finally {
                if (isActive) loginWorking = false
            }
        }
    }

    private suspend fun activateProfile(profile: NeteaseAccount) {
        account = profile
        Netease.activeAccountID = profile.id
        val records = work.getWorkInfosByTag(AudioDownloadWorker.TAG)
        updateDownloads(withContext(Dispatchers.IO) { records.get() })
    }

    private suspend fun showProfile(profile: NeteaseAccount) {
        activateProfile(profile)
        accountStatus = "正在载入我的歌单"
        cloudPlaylists = withContext(Dispatchers.IO) { Netease.userPlaylists(profile.id) }
        accountStatus = if (cloudPlaylists.isEmpty()) "暂无云端歌单" else null
    }

    fun cancelLogin() {
        if (!loginWorking) return
        accountJob?.cancel()
        loginUrl = null
        loginWorking = false
        accountStatus = null
    }

    fun refreshCloudPlaylists() {
        if (account != null && !loginWorking) refreshAccount()
    }

    fun signOut() {
        accountJob?.cancel()
        accountJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { vault.clear() }
                Netease.session = emptyMap()
                Netease.activeAccountID = null
                downloaded = emptyList()
                downloads = emptyMap()
                account = null
                cloudPlaylists = emptyList()
                accountStatus = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountStatus = "清除登录数据失败"
            }
        }
    }

    private suspend fun updateDownloads(records: List<WorkInfo>) {
        val scope = account?.id ?: return
        val prefix = "${AudioDownloadWorker.TAG}:$scope:"
        val finished = withContext(Dispatchers.IO) { offline.tracks(scope) }
        if (account?.id != scope) return
        downloaded = finished
        val scoped = records.mapNotNull { info -> info.tags.firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)?.let { it to info } }
        downloads = scoped.groupBy({ it.first }, { it.second }).mapValues { (_, info) ->
            info.firstOrNull { !it.state.isFinished }
                ?: info.firstOrNull { it.state == WorkInfo.State.SUCCEEDED }
                ?: info.first()
        }
    }

    fun download(track: Track) {
        val scope = account?.id ?: return
        if (track.id.toLongOrNull() == null || downloaded.any { it.id == track.id }) return
        val name = AudioDownloadWorker.name(scope, track.id)
        val request = OneTimeWorkRequestBuilder<AudioDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setInputData(workDataOf("account" to scope, "track" to track.toJson().toString()))
            .addTag(AudioDownloadWorker.TAG).addTag(name).build()
        work.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
    }

    fun cancelDownload(track: Track) {
        account?.id?.let { work.cancelUniqueWork(AudioDownloadWorker.name(it, track.id)) }
    }

    fun removeDownload(track: Track) {
        val scope = account?.id ?: return
        val id = track.id.toLongOrNull() ?: return
        viewModelScope.launch {
            val remaining = withContext(Dispatchers.IO) {
                offline.remove(scope, id)
                offline.tracks(scope)
            }
            if (account?.id == scope) downloaded = remaining
        }
    }

    fun loadCharts() {
        if (charts.isNotEmpty() || chartJob?.isActive == true) return
        chartError = false
        loadingCharts = true
        chartJob = viewModelScope.launch {
            try {
                charts = withContext(Dispatchers.IO) { Netease.charts() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                chartError = true
            } finally {
                if (isActive) loadingCharts = false
            }
        }
    }

    fun openCollection(entry: CatalogEntry) {
        collectionJob?.cancel()
        collection = entry
        collectionTracks = emptyList()
        collectionError = false
        loadingCollection = true
        collectionJob = viewModelScope.launch {
            try {
                collectionTracks = withContext(Dispatchers.IO) { Netease.collection(entry) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                collectionError = true
            } finally {
                if (isActive) loadingCollection = false
            }
        }
    }

    fun closeCollection() {
        collectionJob?.cancel()
        collection = null
    }

    fun play(tracks: List<Track>, index: Int) {
        if (index !in tracks.indices) return
        val player = controller ?: run { playbackError = "播放器正在连接，请稍后重试"; return }
        playbackError = null
        player.setMediaItems(tracks.map(Track::mediaItem), index, 0)
        player.prepare()
        player.play()
    }

    fun togglePlay() {
        val player = controller ?: return
        if (player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            player.play()
        }
    }

    fun previous() { controller?.seekToPrevious() }
    fun next() { controller?.seekToNextMediaItem() }
    fun seek(value: Long) { controller?.seekTo(value) }
    fun seekQueue(index: Int) {
        val player = controller ?: return
        player.seekToDefaultPosition(index)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    fun append(track: Track) {
        val player = controller ?: return
        if (player.mediaItemCount == 0) play(listOf(track), 0) else player.addMediaItem(track.mediaItem())
    }

    fun removeFromQueue(index: Int) { controller?.removeMediaItem(index) }

    fun cycleRepeat() {
        val player = controller ?: return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }

    fun favorite(track: Track) {
        favorites = if (favorites.any { it.id == track.id }) favorites.filterNot { it.id == track.id }
        else listOf(track) + favorites
        library.update(Library.FAVORITES, favorites)
    }

    fun importAudio(uris: List<Uri>) {
        if (uris.isEmpty()) return
        libraryError = null
        viewModelScope.launch {
            val additions = withContext(Dispatchers.IO) {
                uris.distinct().mapNotNull { uri -> runCatching { readAudio(uri) }.getOrNull() }
            }
            local = (local + additions).distinctBy(Track::id)
            library.update(Library.LOCAL, local)
            if (additions.size != uris.distinct().size) libraryError = "部分文件无法保存读取权限"
        }
    }

    fun removeLocal(track: Track) {
        local = local.filterNot { it.id == track.id }
        favorites = favorites.filterNot { it.id == track.id }
        library.update(Library.LOCAL, local)
        library.update(Library.FAVORITES, favorites)
    }

    private fun readAudio(uri: Uri): Track {
        val resolver = app.contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().ifBlank { "本地音频" }
        val metadata = MediaMetadataRetriever()
        try {
            runCatching { metadata.setDataSource(app, uri) }
            fun value(key: Int) = runCatching { metadata.extractMetadata(key) }.getOrNull().orEmpty()
            return Track(
                "local:$uri", value(MediaMetadataRetriever.METADATA_KEY_TITLE).ifBlank { filename },
                value(MediaMetadataRetriever.METADATA_KEY_ARTIST).ifBlank { "本地文件" },
                value(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                duration = value(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0,
                localUri = uri.toString(),
            )
        } finally {
            metadata.release()
        }
    }

    fun loadLyrics(track: Track?, retry: Boolean = false) {
        if (lyricTrack == track?.id && !retry) return
        lyricTrack = track?.id
        lyricJob?.cancel()
        lyrics = emptyList()
        lyricsError = null
        val id = track?.id
        loadingLyrics = id != null && track.localUri == null
        if (!loadingLyrics || id == null) return
        lyricJob = viewModelScope.launch {
            try {
                lyrics = withContext(Dispatchers.IO) {
                    val payload = if (id.startsWith("qq:")) QQMusic.lyrics(id.removePrefix("qq:"))
                    else Netease.lyrics(id.toLong())
                    Lyrics.parse(payload.original, payload.translation, payload.timed, payload.romanization)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (lyricTrack == id) lyricsError = "歌词加载失败"
            } finally {
                if (isActive && lyricTrack == id) loadingLyrics = false
            }
        }
    }

    override fun onCleared() {
        MediaController.releaseFuture(controllerFuture)
    }
}
