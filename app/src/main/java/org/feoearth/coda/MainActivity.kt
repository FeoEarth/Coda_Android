package org.feoearth.coda

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionCommand
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.common.util.concurrent.ListenableFuture
import androidx.media3.session.SessionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor

class MainActivity : ComponentActivity() {
    private val model by viewModels<CodaModel>()
    private var pendingSearch by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        enableEdgeToEdge()
        if (savedInstanceState == null) acceptMediaSearch(intent)
        else pendingSearch = savedInstanceState.getString(PENDING_SEARCH_KEY)
        setContent {
            CodaTheme {
                val onboardingPending = model.onboarding.nextStep != null
                CodaScreen(model, pendingSearch.takeUnless { onboardingPending }) { pendingSearch = null }
                if (onboardingPending) FirstLaunchOnboarding(model, onDecline = ::finish)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PENDING_SEARCH_KEY, pendingSearch)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptMediaSearch(intent)
    }

    private fun acceptMediaSearch(intent: Intent) {
        if (intent.action != android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.getStringExtra(android.app.SearchManager.QUERY)?.take(250) ?: return
        pendingSearch = query.trim().takeIf(String::isNotEmpty)
    }

    private companion object {
        const val PENDING_SEARCH_KEY = "pending-media-search"
    }
}

private data class CatalogSearch(val keyword: String, val provider: MusicProvider)

internal data class CatalogSearchResult(
    val data: CatalogResults? = null, val error: String? = null, val loadingMore: Boolean = false,
) {
    val loading: Boolean get() = data == null && error == null
}

data class DiscoveryState(
    val entries: List<CatalogEntry> = emptyList(), val tracks: List<Track> = emptyList(),
    val loading: Boolean = false, val error: String? = null,
    internal val ranks: Map<String, ChartRank> = emptyMap(),
    internal val next: Int? = null,
    internal val seed: Track? = null,
)

internal enum class DiscoveryFeed(val title: String) {
    Playlists("推荐歌单"), Daily("每日推荐"), Radio("私人漫游"), Trending("近期热播"),
    Regional("分地区热门"), RegionalSelection("分地区热门"), NewSongs("新歌速递"), Radios("电台"),
    LikedSuggestions("根据你喜爱的歌曲推荐"), SongSuggestions("根据歌曲为你推荐"),
}

internal enum class HomeAccountState { Restoring, Guest, SignedIn, Expired }

internal val MusicProvider.usesRecommendationHome: Boolean
    get() = this == MusicProvider.Netease || this == MusicProvider.QQ

internal fun MusicProvider.homeDiscoveryFeeds(songRows: Boolean): List<DiscoveryFeed> = when {
    this == MusicProvider.Netease && songRows -> listOf(DiscoveryFeed.Trending, DiscoveryFeed.Regional)
    this == MusicProvider.QQ && songRows -> listOf(DiscoveryFeed.Trending, DiscoveryFeed.NewSongs)
    this == MusicProvider.QQ -> listOf(DiscoveryFeed.Playlists, DiscoveryFeed.Radios)
    else -> listOf(DiscoveryFeed.Playlists)
}

internal data class CollectionState(
    val details: CollectionDetails = CollectionDetails(), val loading: Boolean = false, val error: String? = null,
) {
    val tracks: List<Track> get() = details.tracks
}

internal data class CatalogPageState(
    val entries: List<CatalogEntry> = emptyList(),
    val next: String? = null,
    val loaded: Set<String?> = emptySet(),
    val loading: Boolean = false,
    val error: Boolean = false,
    val continuing: Boolean = false,
) {
    val canLoadMore: Boolean get() = !loading && (error || next != null)

    fun append(page: CatalogPage): CatalogPageState {
        val visited = loaded + next
        val merged = (entries + page.entries).distinctBy { it.remoteKey ?: it.id.toString() }
        val nextPage = page.next?.takeIf { it !in visited && (merged.size > entries.size || page.entries.isEmpty()) }
        return CatalogPageState(entries = merged, next = nextPage, loaded = visited)
    }
}

internal data class ListeningState(
    val entries: List<ListeningEntry> = emptyList(),
    val loading: Boolean = true,
    val error: Boolean = false,
    val loadedAt: Long = 0,
)

internal data class MusicCloudState(
    val snapshot: NeteaseCloudSnapshot? = null,
    val loading: Boolean = false,
    val error: Boolean = false,
)
internal data class QQCloudState(val files: List<QQCloudFile> = emptyList(), val loading: Boolean = false, val error: Boolean = false)

internal enum class QrLoginPhase { Idle, Loading, Waiting, Confirming, Expired, Failed }

internal data class ProviderAccountState(
    val nickname: String? = null, val playlists: List<CatalogEntry> = emptyList(), val qr: String? = null,
    val qrImage: ByteArray? = null,
    val status: String? = null, val working: Boolean = false,
    val avatar: String? = null,
    val qrPhase: QrLoginPhase = QrLoginPhase.Idle,
)

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class CodaModel(private val app: android.app.Application) : AndroidViewModel(app) {
    private val library = Library(app)
    private val vault = AccountVault(app)
    private val offline = OfflineLibrary(app)
    private val lx = LxSource(app)
    private val handoff = PlaybackSync(app)
    private var handoffJob: Job? = null
    private val work = WorkManager.getInstance(app)
    private var downloadRecords = emptyList<WorkInfo>()
    private var downloadRefresh: Job? = null
    private var previousDownloadScopes = emptyList<String>()
    private var kugouScope by mutableStateOf<String?>(null)
    private val controllerFuture = MediaController.Builder(
        app, SessionToken(app, ComponentName(app, PlaybackService::class.java)),
    ).buildAsync()
    private val searchJobs = mutableMapOf<CatalogKind, Job>()
    private val searchResults = mutableStateMapOf<CatalogKind, CatalogSearchResult>()
    private var searchRequest by mutableStateOf<CatalogSearch?>(null)
    private var songComments: SongCommentsStore? = null
    private var neteaseCommentsRevision by mutableIntStateOf(0)
    private var qishuiCommentsRevision by mutableIntStateOf(0)
    private var lyricJob: Job? = null
    private var chartJob: Job? = null
    private val discoveryJobs = mutableMapOf<DiscoveryFeed, Job>()
    private val discoveryFeeds = mutableStateMapOf<DiscoveryFeed, DiscoveryState>()
    private var libraryUpdateJob: Job? = null
    private val subscriptionJobs = mutableMapOf<CatalogKind, Job>()
    private val subscriptions = mutableStateMapOf<CatalogKind, DiscoveryState>()
    private val qqSubscriptions = mutableStateMapOf<CatalogKind, DiscoveryState>()
    private val qqSubscriptionJobs = mutableMapOf<CatalogKind, Job>()
    private var qqCloudJob: Job? = null
    internal var qqCloud by mutableStateOf(QQCloudState())
        private set
    internal var qqLikedIDs by mutableStateOf<Set<String>>(emptySet())
        private set
    private val listeningJobs = mutableMapOf<Pair<MusicProvider, ListeningPeriod>, Job>()
    private val listeningPages = mutableStateMapOf<Pair<MusicProvider, ListeningPeriod>, ListeningState>()
    private var listeningStatisticsJob: Job? = null
    internal var listeningStatistics by mutableStateOf<ListeningStatistics?>(null)
        private set
    private var cloudPlaylistRevision = 0
    internal var cloudPlaylistsReady by mutableStateOf(false)
        private set
    private var musicCloudJob: Job? = null
    internal var musicCloud by mutableStateOf(MusicCloudState())
        private set
    private var subscriptionSession by mutableStateOf<Pair<Long, Map<String, String>>?>(null)
    internal var subscriptionSessionVersion by mutableIntStateOf(0)
        private set
    private var chartProvider by mutableStateOf<MusicProvider?>(null)
    private var previewJob: Job? = null
    private var sidebarPlaybackJob: Job? = null
    private var previewEntry: CatalogEntry? = null
    private val homePreviewJobs = mutableMapOf<Long, Job>()
    private val homePreviews = mutableStateMapOf<Long, DiscoveryState>()
    private var radarJob: Job? = null
    private var radarFetchedAt = 0L
    private var likedCoverJob: Job? = null
    private var likedCoverIds: Set<Long>? = null
    private var heartbeatJob: Job? = null
    private var homeRestoringAccounts by mutableStateOf(setOf(MusicProvider.Netease, MusicProvider.QQ))
    private var homeQQExpired by mutableStateOf(false)
    private val providerJobs = mutableMapOf<MusicProvider, Job>()
    private var accountJob: Job? = null
    private var accountSwitchJob: Job? = null
    private var nextNeteaseRenewal = 0L
    private val collectionJobs = mutableMapOf<CatalogEntry, Job>()
    private val collections = mutableStateMapOf<CatalogEntry, CollectionState>()
    private val artistAlbumJobs = mutableMapOf<CatalogEntry, Job>()
    private val artistAlbums = mutableStateMapOf<CatalogEntry, CatalogPageState>()
    private val explorePlaylists = mutableStateMapOf<String, CatalogPageState>()
    private val explorePlaylistJobs = mutableMapOf<String, Job>()
    internal var qqPlaylistCategories by mutableStateOf<List<QQPlaylistCategory>>(emptyList())
        private set
    private var qqCategoriesJob: Job? = null
    internal var neteaseHomeRegion by mutableStateOf(NeteaseHomeRegion.All)
        private set
    internal var personalFmPlaying by mutableStateOf(false)
        private set
    private var fmMore: Job? = null
    private var fmPage: Int? = null
    private var fmSource: MusicProvider? = null
    private var nextRadioFetch = 0L
    private var qqGuessRadio = false
    private var radioStartJob: Job? = null
    private var suggestionSeeds = emptyList<Long>()
    private var suggestionsHaveLikes: Boolean? = null
    private var qqLikedTracks = emptyList<Track>()
    private var lyricTrack: String? = null

    private var controller: MediaController? = null
    var downloaded by mutableStateOf<List<Track>>(emptyList())
        private set
    var downloads by mutableStateOf<Map<String, WorkInfo>>(emptyMap())
        private set
    var downloadTasks by mutableStateOf<List<Pair<Track, WorkInfo>>>(emptyList())
        private set
    var account by mutableStateOf<NeteaseAccount?>(null)
        private set
    var cloudPlaylists by mutableStateOf<List<CatalogEntry>>(emptyList())
        private set
    internal var providerAccounts by mutableStateOf<Map<MusicProvider, ProviderAccountState>>(emptyMap())
        private set
    internal var savedMusicAccounts by mutableStateOf<List<SavedMusicAccount>>(emptyList())
        private set
    internal val savedAccountStatuses = mutableStateMapOf<Pair<MusicProvider, String>, MusicAccountStatus>()
    internal var accountTransferStatus by mutableStateOf<String?>(null)
        private set
    internal var transferringAccounts by mutableStateOf(false)
        private set
    internal var accountSignInRevision by mutableIntStateOf(0)
        private set
    internal var accountNavigationRevision by mutableIntStateOf(0)
        private set
    var loginUrl by mutableStateOf<String?>(null)
        private set
    internal var neteaseQrPhase by mutableStateOf(QrLoginPhase.Idle)
        private set
    var accountStatus by mutableStateOf<String?>(null)
        private set
    internal var neteaseSmsSentAt by mutableLongStateOf(0L)
        private set
    var loginWorking by mutableStateOf(false)
        private set
    var charts by mutableStateOf<List<CatalogEntry>>(emptyList())
        private set
    var chartError by mutableStateOf(false)
        private set
    var loadingCharts by mutableStateOf(false)
        private set
    var chartPreview by mutableStateOf(DiscoveryState())
        private set
    internal var homeRadar by mutableStateOf(DiscoveryState(loading = true))
        private set
    internal var homeLikedCovers by mutableStateOf<List<String>>(emptyList())
        private set
    var selectedProvider by mutableStateOf(MusicProvider.entries.firstOrNull {
        it.name == library.preferences.getString("browse-provider", null)
    } ?: MusicProvider.Netease)
        private set
    internal var onboarding by mutableStateOf(OnboardingProgress(
        acceptedDisclaimerVersion = library.preferences.getInt(Disclaimer.ACCEPTED_VERSION_KEY, 0),
        signInStepCompleted = library.preferences.getBoolean(OnboardingProgress.SIGN_IN_COMPLETED_KEY, false),
    ))
        private set
    internal var autoCheckUpdates by mutableStateOf(library.preferences.getBoolean("auto-check-updates", true))
        private set
    internal var updateCheck by mutableStateOf<UpdateCheck>(UpdateCheck.Idle)
        private set
    internal var startupUpdate by mutableStateOf<AndroidRelease?>(null)
        private set
    private var checkedUpdatesAtStartup = false
    var cloudLibraryStatus by mutableStateOf<String?>(null)
        private set
    var cloudLibraryUpdating by mutableStateOf(false)
        private set
    var cloudLikedIDs by mutableStateOf<Set<Long>>(emptySet())
        private set
    var favorites by mutableStateOf(library.tracks(Library.FAVORITES))
        private set
    var history by mutableStateOf(library.tracks(Library.HISTORY))
        private set
    var handoffConnected by mutableStateOf(handoff.connected)
        private set
    var handoffOffers by mutableStateOf<List<PlaybackOffer>>(emptyList())
        private set
    var handoffStatus by mutableStateOf<String?>(null)
        private set
    var handoffWorking by mutableStateOf(false)
        private set
    var alternateStreams by mutableStateOf(library.preferences.getBoolean("alternate-streams", true))
        private set
    var customAvailable by mutableStateOf(lx.available())
        private set
    var customEnabled by mutableStateOf(lx.enabled())
        private set
    var customError by mutableStateOf<String?>(null)
        private set
    var customWorking by mutableStateOf(false)
        private set
    var audioQuality by mutableStateOf(AudioQuality.fromWire(library.preferences.getString("audio-quality", null)))
        private set
    internal var alwaysHighestQuality by mutableStateOf(library.preferences.getBoolean("always-highest-quality", false))
        private set
    private var qualityPreferenceRevision = 0L
    internal var playbackQuality by mutableStateOf(PlaybackQualityState())
        private set
    internal var playbackOutput by mutableStateOf(PlaybackOutput.current)
        private set
    private var qualityOptions by mutableStateOf<List<DetectedQuality>?>(null)
    private var qualityFailed by mutableStateOf(false)
    private data class QualityQuery(
        val trackId: String, val origin: PlaybackOrigin, val account: String?, val output: AudioOutputCapabilities,
    )
    private var qualityTrack by mutableStateOf<QualityQuery?>(null)
    private var qualityOptionsJob: Job? = null
    private var qualityCommand: ListenableFuture<SessionResult>? = null
    internal var qualityNotice by mutableStateOf<String?>(null)
        private set
    var stayAwake by mutableStateOf(library.preferences.getBoolean("stay-awake", false))
        private set
    var mixAudio by mutableStateOf(library.preferences.getBoolean(MIX_AUDIO, false))
        private set
    var sleepDeadline by mutableStateOf(library.preferences.getLong("sleep-deadline", 0L))
        private set
    var local by mutableStateOf(library.tracks(Library.LOCAL))
        private set
    var current by mutableStateOf<Track?>(null)
        private set
    internal var playbackQueue by mutableStateOf(PlaybackQueue())
        private set
    var queueIndex by mutableStateOf(-1)
        private set
    var playing by mutableStateOf(false)
        private set
    internal var playbackRequested by mutableStateOf(false)
        private set
    var playingPreview by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    var position by mutableStateOf(0L)
        private set
    var duration by mutableStateOf(0L)
        private set
    internal var lyricPlaybackClock by mutableStateOf(LyricPlaybackClock())
        private set
    var repeatMode by mutableStateOf(Player.REPEAT_MODE_OFF)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var lyricOffset by mutableStateOf(0L)
        private set
    var showPlayerLyrics by mutableStateOf(library.preferences.getBoolean("player-lyrics-visible", true))
        private set
    var showTranslation by mutableStateOf(library.preferences.getBoolean("lyrics-translation", true))
        private set
    var showRomanization by mutableStateOf(library.preferences.getBoolean("lyrics-romanization", true))
        private set
    var lyrics by mutableStateOf<List<LyricLine>>(emptyList())
        private set
    var loadingLyrics by mutableStateOf(false)
        private set
    var lyricsError by mutableStateOf<String?>(null)
        private set
    var playbackError by mutableStateOf<String?>(null)
        private set
    var libraryError by mutableStateOf<String?>(null)
        private set

    private val libraryObserver = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
        when (key) {
            Library.HISTORY -> history = library.tracks(Library.HISTORY)
            "sleep-deadline" -> sleepDeadline = preferences.getLong("sleep-deadline", 0L)
            MIX_AUDIO -> mixAudio = preferences.getBoolean(MIX_AUDIO, false)
            NETEASE_HISTORY_REVISION -> if (selectedProvider == MusicProvider.Netease && account != null) {
                ListeningPeriod.entries.filter { (MusicProvider.Netease to it) in listeningPages }
                    .forEach { loadListening(it, refresh = true) }
                if (listeningStatistics != null) loadListeningStatistics()
            }
        }
    }

    init {
        Netease.configure(app)
        QQMusic.configure(app)
        if (!onboarding.signInStepCompleted && vault.hasSavedAccount()) {
            saveOnboarding(onboarding.copy(signInStepCompleted = true))
        }
        library.preferences.registerOnSharedPreferenceChangeListener(libraryObserver)
        refreshAccount()
        refreshProviderAccount(MusicProvider.QQ)
        refreshProviderAccount(MusicProvider.Bodian)
        refreshProviderAccount(MusicProvider.Kugou)
        refreshProviderAccount(MusicProvider.Qishui)
        viewModelScope.launch {
            readSavedAccounts()
            while (isActive) {
                delay(60 * 60 * 1000L)
                if (account != null && !loginWorking) refreshAccount()
                if (profileNickname(MusicProvider.QQ) != null) refreshProviderAccount(MusicProvider.QQ)
            }
        }
        viewModelScope.launch {
            work.getWorkInfosByTagFlow(AudioDownloadWorker.TAG).collect { records ->
                downloadRecords = records
                refreshDownloadSnapshot()
            }
        }
        viewModelScope.launch { PlayerQuality.updates.collect { playbackQuality = it } }
        viewModelScope.launch { PlaybackOutput.updates.collect { playbackOutput = it } }
        controllerFuture.addListener({
            runCatching { controllerFuture.get() }.onSuccess { connected ->
                controller = connected
                connected.addListener(object : Player.Listener {
                    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) updateQueue(connected)
                    }

                    override fun onEvents(player: Player, events: Player.Events) {
                        updatePlayer(player, events.contains(Player.EVENT_POSITION_DISCONTINUITY))
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        viewModelScope.launch {
                            // The service clears recoverable errors when it prepares the next source.
                            delay(500)
                            if (connected.playerError !== error) return@launch
                            val unavailable = generateSequence<Throwable>(error) { it.cause }.any { it is TrackUnavailable }
                            playbackError = if (unavailable) "找不到可用的完整音频"
                            else "播放失败，请检查网络或本地文件后重试"
                        }
                    }
                })
                updateQueue(connected)
                updatePlayer(connected)
            }.onFailure { playbackError = "无法连接播放器" }
        }, Executor { command -> android.os.Handler(android.os.Looper.getMainLooper()).post(command) })
    }

    private fun updatePlayer(player: Player, discontinuity: Boolean = false) {
        val track = player.currentMediaItem?.track()
        val trackChanged = track?.id != current?.id
        if (trackChanged) {
            songComments?.close()
            songComments = null
            lyricOffset = track?.id?.let { library.preferences.getLong("lyric-offset:$it", 0L) } ?: 0L
            qualityOptionsJob?.cancel()
            qualityTrack = null
        }
        current = track
        playingPreview = player.currentMediaItem?.mediaMetadata?.extras?.getBoolean(PREVIEW_KEY) == true
        queueIndex = if (player.mediaItemCount > 0) player.currentMediaItemIndex else -1
        playing = player.isPlaying
        playbackRequested = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        buffering = player.playbackState == Player.STATE_BUFFERING
        repeatMode = player.repeatMode
        shuffle = player.shuffleModeEnabled
        if (player.playerError == null) playbackError = null
        updatePosition(discontinuity || trackChanged)
        if (trackChanged || player.isPlaying) refillRadio(player)
    }

    private fun updateQueue(player: Player) {
        val slots = (0 until player.mediaItemCount).mapNotNull { index ->
            player.getMediaItemAt(index).track()?.let { QueueSlot(index, it) }
        }
        playbackQueue = PlaybackQueue(playbackQueue.generation + 1, slots)
    }

    fun updatePosition() = updatePosition(discontinuity = false)

    private fun updatePosition(discontinuity: Boolean) {
        val player = controller ?: return
        position = player.currentPosition.coerceAtLeast(0)
        val sampledAt = System.nanoTime()
        duration = player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        val rate = if (player.isPlaying) player.playbackParameters.speed.toDouble() else 0.0
        lyricPlaybackClock = lyricPlaybackClock.resample(position / 1000.0, rate, duration / 1000.0, sampledAt, discontinuity)
    }

    internal fun acceptFirstLaunchDisclaimer() = saveOnboarding(onboarding.acceptDisclaimer())

    internal fun completeFirstLaunch(provider: MusicProvider? = null) {
        val completed = onboarding.finishSignIn()
        if (completed == onboarding) return
        if (provider != null) {
            if (profileNickname(provider) == null) return
            selectProvider(provider)
        }
        saveOnboarding(completed)
    }

    private fun saveOnboarding(progress: OnboardingProgress) {
        if (onboarding == progress) return
        library.preferences.edit()
            .putInt(Disclaimer.ACCEPTED_VERSION_KEY, progress.acceptedDisclaimerVersion)
            .putBoolean(OnboardingProgress.SIGN_IN_COMPLETED_KEY, progress.signInStepCompleted)
            .apply()
        onboarding = progress
    }

    fun selectProvider(provider: MusicProvider) {
        if (selectedProvider == provider) return
        cancelSidebarPlayback()
        heartbeatJob?.cancel()
        clearDiscovery()
        selectedProvider = provider
        library.preferences.edit().putString("browse-provider", provider.name).apply()
        clearSearch()
        loadCharts(provider)
    }

    fun clearSearch() {
        searchJobs.values.forEach(Job::cancel)
        searchJobs.clear()
        searchRequest = null
        searchResults.clear()
    }

    internal fun searchResult(raw: String, kind: CatalogKind, provider: MusicProvider): CatalogSearchResult =
        searchResults[kind]?.takeIf { searchRequest == CatalogSearch(raw.trim(), provider) } ?: CatalogSearchResult()

    internal fun search(raw: String, tab: SearchTab, provider: MusicProvider) {
        val keyword = raw.trim()
        if (keyword.isEmpty() || provider == MusicProvider.Qishui) return
        val request = CatalogSearch(keyword, provider)
        if (searchRequest != request) {
            clearSearch()
            searchRequest = request
        }
        val kinds = tab.kind?.let(::listOf) ?: CatalogKind.entries
        kinds.forEach { kind ->
            if (searchJobs[kind]?.isActive == true || searchResults[kind]?.data != null) return@forEach
            loadSearchPage(request, kind, null)
        }
    }

    internal fun loadNextSearch(raw: String, kind: CatalogKind, provider: MusicProvider) {
        val request = CatalogSearch(raw.trim(), provider)
        if (searchRequest != request || searchJobs[kind]?.isActive == true) return
        val current = searchResults[kind]?.data?.takeIf { it.nextOffset != null } ?: return
        loadSearchPage(request, kind, current)
    }

    private fun loadSearchPage(request: CatalogSearch, kind: CatalogKind, previous: CatalogResults?) {
        val (keyword, provider) = request
        val offset = previous?.nextOffset
        searchResults[kind] = CatalogSearchResult(data = previous, loadingMore = previous != null)
        searchJobs[kind] = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    when (provider) {
                        MusicProvider.Netease -> Netease.search(keyword, kind, offset ?: 0, if (kind == CatalogKind.Songs) 100 else 50)
                        MusicProvider.QQ -> QQMusic.searchCatalog(keyword, kind, offset ?: 1)
                        MusicProvider.Bodian -> Bodian.search(keyword, kind)
                        MusicProvider.Kugou -> Kugou.searchCatalog(keyword, kind)
                        MusicProvider.Qishui -> CatalogResults()
                    }
                }
                if (searchRequest == request) searchResults[kind] = CatalogSearchResult(data = previous?.append(result) ?: result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (searchRequest == request) searchResults[kind] = CatalogSearchResult(previous, error.localizedMessage ?: "搜索失败，请重试")
            } finally {
                if (isActive && searchRequest == request) searchJobs.remove(kind)
            }
        }
    }

    fun refreshProviderAccount(provider: MusicProvider) {
        if (providerJobs[provider]?.isActive == true) return
        providerJobs[provider] = viewModelScope.launch {
            try {
                val stored = withContext(Dispatchers.IO) { vault.providerSession(provider) }
                if (stored.isNotEmpty()) {
                    if (provider == MusicProvider.QQ) {
                        applyProviderCredentials(provider, stored)
                        withContext(Dispatchers.IO) { QQMusic.renewSession() }
                    }
                    loadProviderAccount(provider, if (provider == MusicProvider.QQ) QQMusic.credentials else stored)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (provider == MusicProvider.QQ && error is QQServiceError && QQServiceError.isExpired(error.code)) {
                    homeQQExpired = true
                }
                updateProviderAccount(provider) { it.copy(status = "${provider.label}歌单加载失败") }
            } finally {
                if (provider == MusicProvider.QQ) homeRestoringAccounts -= provider
            }
        }
    }

    private suspend fun loadProviderAccount(
        provider: MusicProvider, credentials: Map<String, String>,
    ) {
        applyProviderCredentials(provider, credentials)
        updateProviderAccount(provider) {
            it.copy(qr = null, qrImage = null, nickname = credentials["nickname"].orEmpty().ifBlank { "${provider.label}账号" },
                status = "正在载入我的歌单", avatar = credentials["avatar"]?.takeIf { url -> url.startsWith("https://") },
                qrPhase = QrLoginPhase.Idle)
        }
        val playlists = withContext(Dispatchers.IO) {
            when (provider) {
                MusicProvider.QQ -> QQMusic.playlists(credentials)
                MusicProvider.Bodian -> Bodian.playlists(credentials)
                MusicProvider.Kugou -> Kugou.playlists(credentials)
                MusicProvider.Qishui -> Qishui.playlists(credentials)
                else -> emptyList()
            }
        }
        updateProviderAccount(provider) {
            it.copy(playlists = playlists, status = if (playlists.isEmpty()) "暂无云端歌单" else null)
        }
        if (provider == MusicProvider.QQ) {
            homeQQExpired = false
            val profile = withContext(Dispatchers.IO) { runCatching { QQLibrary().profile() }.getOrNull() }
            val active = QQMusic.credentials
            val updated = active + listOfNotNull(profile?.first?.let { "nickname" to it }, profile?.second?.let { "avatar" to it })
            if (active["uin"] == credentials["uin"] && updated != active && withContext(Dispatchers.IO) { vault.updateQQSession(active, updated) }) {
                QQMusic.credentials = updated
                updateProviderAccount(provider) { it.copy(nickname = updated["nickname"], avatar = updated["avatar"]) }
                readSavedAccounts()
            }
            val liked = withContext(Dispatchers.IO) { runCatching { QQLibrary().likedSongs() }.getOrNull() }
            if (QQMusic.credentials["uin"] == credentials["uin"] && liked != null) updateQQLikedTracks(liked)
        }
    }

    internal fun startQrLogin(provider: MusicProvider, channel: QQLoginChannel = QQLoginChannel.QQ, addOnly: Boolean = false) {
        when (provider) {
            MusicProvider.Netease -> startLogin(addOnly)
            MusicProvider.Qishui -> Unit
            else -> startProviderLogin(provider, channel, addOnly)
        }
    }

    internal fun cancelAccountSignIn(provider: MusicProvider, adding: Boolean = false) {
        if (!adding && profileNickname(provider) != null) return
        if (provider == MusicProvider.Netease) cancelLogin() else cancelProviderLogin(provider)
    }

    private fun startProviderLogin(provider: MusicProvider, channel: QQLoginChannel, addOnly: Boolean) {
        providerJobs[provider]?.cancel()
        updateProviderAccount(provider) {
            it.copy(qr = null, qrImage = null, working = true, status = "正在生成二维码", qrPhase = QrLoginPhase.Loading)
        }
        providerJobs[provider] = viewModelScope.launch {
            try {
                if (provider == MusicProvider.QQ && channel != QQLoginChannel.QQ) {
                    val show: (ByteArray) -> Unit = { image ->
                        updateProviderAccount(provider) {
                            it.copy(qrImage = image, status = "请用${channel.scanner}扫码", qrPhase = QrLoginPhase.Waiting)
                        }
                    }
                    val scanned: () -> Unit = {
                        updateProviderAccount(provider) { it.copy(status = "请在${channel.scanner}内确认", qrPhase = QrLoginPhase.Confirming) }
                    }
                    val credentials = if (channel == QQLoginChannel.WeChat) QQAdditionalLogin.wechat(show, scanned)
                        else QQAdditionalLogin.musicApp(show, scanned)
                    finishProviderLogin(provider, credentials, addOnly)
                    return@launch
                }
                val bodian = provider == MusicProvider.Bodian
                val qq = if (provider == MusicProvider.QQ) QQLogin() else null
                val key: String?
                if (qq != null) {
                    val image = withContext(Dispatchers.IO) { qq.qrImage() }
                    key = null
                    updateProviderAccount(provider) {
                        it.copy(qrImage = image, status = "请用 QQ App 扫码", qrPhase = QrLoginPhase.Waiting)
                    }
                } else {
                    key = withContext(Dispatchers.IO) { if (bodian) Bodian.qrKey() else Kugou.qrKey() }
                    updateProviderAccount(provider) {
                        it.copy(qr = if (bodian) Bodian.qrUrl(key) else Kugou.qrUrl(key),
                            status = "请用${provider.label} App 扫码", qrPhase = QrLoginPhase.Waiting)
                    }
                }
                val deadline = android.os.SystemClock.elapsedRealtime() + if (bodian) 300_000 else 180_000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    val poll = withContext(Dispatchers.IO) {
                        if (qq != null) qq.poll()
                        else if (bodian) Bodian.poll(requireNotNull(key)) else Kugou.poll(requireNotNull(key))
                    }
                    when (poll.code) {
                        800 -> break
                        802 -> updateProviderAccount(provider) {
                            it.copy(status = "请在${provider.label} App 内确认", qrPhase = QrLoginPhase.Confirming)
                        }
                        803 -> {
                            finishProviderLogin(provider, poll.cookies, addOnly)
                            return@launch
                        }
                    }
                    delay(2_000)
                }
                updateProviderAccount(provider) {
                    it.copy(qr = null, qrImage = null, status = "二维码已过期，请重新生成", qrPhase = QrLoginPhase.Expired)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LoginQrExpired) {
                updateProviderAccount(provider) {
                    it.copy(qr = null, qrImage = null, status = "二维码已过期，请重新生成", qrPhase = QrLoginPhase.Expired)
                }
            } catch (error: Exception) {
                updateProviderAccount(provider) {
                    if (it.nickname != null && !addOnly) it.copy(status = "已登录，云端歌单加载失败")
                    else it.copy(qr = null, qrImage = null, status = error.localizedMessage ?: "扫码登录失败", qrPhase = QrLoginPhase.Failed)
                }
            } finally {
                if (isActive) updateProviderAccount(provider) { it.copy(working = false) }
            }
        }
    }

    private suspend fun finishProviderLogin(provider: MusicProvider, credentials: Map<String, String>, addOnly: Boolean) {
        val hadCurrent = profileNickname(selectedProvider) != null
        val replacing = provider == MusicProvider.QQ && QQMusic.credentials["uin"] == credentials["uin"]
        val activate = !addOnly || !hadCurrent || replacing
        withContext(Dispatchers.IO) { vault.storeProvider(provider, credentials, activate) }
        if (provider == MusicProvider.QQ) readSavedAccounts()
        if (!activate) {
            updateProviderAccount(provider) { it.copy(qr = null, qrImage = null, status = null, qrPhase = QrLoginPhase.Idle) }
        } else {
            if (provider == MusicProvider.QQ) resetProviderViews(provider)
            try {
                loadProviderAccount(provider, credentials)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                updateProviderAccount(provider) { it.copy(status = "已登录，云端歌单加载失败") }
            }
        }
        updateProviderAccount(provider) { it.copy(working = false) }
        if (addOnly && !hadCurrent) selectProvider(provider)
        accountSignInRevision++
    }

    private fun cancelProviderLogin(provider: MusicProvider) {
        val current = providerAccounts[provider] ?: return
        if (current.working) providerJobs[provider]?.cancel()
        updateProviderAccount(provider) {
            it.copy(qr = null, qrImage = null, working = false, status = null, qrPhase = QrLoginPhase.Idle)
        }
    }

    fun signOutProvider(provider: MusicProvider) {
        if (selectedProvider == provider) cancelSidebarPlayback()
        providerJobs[provider]?.cancel()
        if (runCatching { vault.clear(provider) }.isFailure) {
            updateProviderAccount(provider) { it.copy(status = "清除登录数据失败") }
            return
        }
        applyProviderCredentials(provider, emptyMap())
        providerAccounts = providerAccounts - provider
        if (provider == MusicProvider.QQ) {
            resetProviderViews(provider)
            viewModelScope.launch { readSavedAccounts() }
        }
    }

    private fun applyProviderCredentials(provider: MusicProvider, credentials: Map<String, String>) {
        if (provider.hasOnlineHistory && recentPlayCredentials(provider) != credentials) resetListeningPages(provider)
        when (provider) {
            MusicProvider.QQ -> QQMusic.credentials = credentials
            MusicProvider.Bodian -> Bodian.credentials = credentials
            MusicProvider.Kugou -> {
                Kugou.credentials = credentials
                kugouScope = credentials["userid"]?.toLongOrNull()?.takeIf { it > 0 }?.let { "kugou-$it" }
                refreshDownloadSnapshot()
            }
            MusicProvider.Qishui -> if (Qishui.credentials != credentials) {
                Qishui.credentials = credentials
                qishuiCommentsRevision += 1
            }
            else -> Unit
        }
    }

    private fun recentPlayCredentials(provider: MusicProvider): Map<String, String> = when (provider) {
        MusicProvider.QQ -> QQMusic.credentials
        MusicProvider.Kugou -> Kugou.credentials
        MusicProvider.Qishui -> Qishui.credentials
        MusicProvider.Bodian -> Bodian.credentials
        else -> emptyMap()
    }

    private fun updateProviderAccount(provider: MusicProvider, update: (ProviderAccountState) -> ProviderAccountState) {
        providerAccounts = providerAccounts + (provider to update(providerAccounts[provider] ?: ProviderAccountState()))
    }

    fun importQishuiTransfer(text: CharSequence?) {
        val provider = MusicProvider.Qishui
        if (providerJobs[provider]?.isActive == true || providerAccounts[provider]?.nickname != null) return
        updateProviderAccount(provider) { it.copy(working = true, status = "正在验证汽水账号") }
        providerJobs[provider] = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) {
                    val transfer = readQishuiTransfer(text)
                    Qishui.account(transfer)
                }
                vault.storeProvider(provider, session.first)
                applyProviderCredentials(provider, session.first)
                updateProviderAccount(provider) {
                    it.copy(nickname = session.first["nickname"], avatar = session.first["avatar"], playlists = session.second,
                        status = if (session.second.isEmpty()) "暂无云端歌单" else null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                updateProviderAccount(provider) { it.copy(status = error.localizedMessage ?: "汽水登录数据导入失败") }
            } finally {
                if (isActive) updateProviderAccount(provider) { it.copy(working = false) }
            }
        }
    }

    private fun refreshAccount() {
        accountJob?.cancel()
        accountJob = viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { vault.load() }
                if (saved.isNotEmpty()) {
                    var cookies = saved
                    val cached = withContext(Dispatchers.IO) { vault.profile() }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now >= nextNeteaseRenewal) {
                        cookies = withContext(Dispatchers.IO) { runCatching { Netease.renewSession(cookies) }.getOrDefault(cookies) }
                        nextNeteaseRenewal = now + if (cookies != saved) 60 * 60_000L else 5 * 60_000L
                    }
                    Netease.session = cookies
                    if (cached != null) activateProfile(cached)
                    val profile = withContext(Dispatchers.IO) { Netease.account(cookies) }
                    if (profile != null) {
                        if (!withContext(Dispatchers.IO) { vault.updateNeteaseSession(saved, cookies, profile) }) return@launch
                        showProfile(profile)
                    }
                    else {
                        account = null
                        Netease.session = emptyMap()
                        resetSubscriptions(null)
                        cloudPlaylists = emptyList()
                        Netease.activeAccountID = null
                        refreshDownloadSnapshot()
                        accountStatus = "登录已失效，请重新扫码"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountStatus = "账号资料加载失败"
            } finally {
                homeRestoringAccounts -= MusicProvider.Netease
            }
        }
    }

    private fun startLogin(addOnly: Boolean) {
        accountJob?.cancel()
        loginUrl = null
        loginWorking = true
        neteaseQrPhase = QrLoginPhase.Loading
        accountStatus = "正在生成二维码"
        accountJob = viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { Netease.qrKey() }
                loginUrl = Netease.qrUrl(key)
                accountStatus = "请用网易云音乐 App 扫码"
                neteaseQrPhase = QrLoginPhase.Waiting
                val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    val poll = withContext(Dispatchers.IO) { Netease.pollLogin(key) }
                    when (poll.code) {
                        800 -> break
                        802 -> {
                            accountStatus = "请在网易云音乐 App 内确认"
                            neteaseQrPhase = QrLoginPhase.Confirming
                        }
                        803 -> {
                            finishNeteaseLogin(poll.cookies, addOnly)
                            return@launch
                        }
                    }
                    delay(2_000)
                }
                loginUrl = null
                accountStatus = "二维码已过期，请重新生成"
                neteaseQrPhase = QrLoginPhase.Expired
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                loginUrl = null
                accountStatus = "扫码登录失败，请重试"
                neteaseQrPhase = QrLoginPhase.Failed
            } finally {
                if (isActive) loginWorking = false
            }
        }
    }

    internal fun sendNeteaseSms(phone: String, country: String) {
        if (loginWorking || neteaseSmsSentAt > 0 && SystemClock.elapsedRealtime() - neteaseSmsSentAt < 60_000) return
        accountStatus = null
        loginWorking = true
        accountJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { Netease.sendSms(phone, country) }
                neteaseSmsSentAt = SystemClock.elapsedRealtime()
                accountStatus = "验证码已发送"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountStatus = error.localizedMessage ?: "发送验证码失败"
            } finally {
                if (isActive) loginWorking = false
            }
        }
    }

    internal fun loginNeteaseSms(phone: String, country: String, code: String, addOnly: Boolean) {
        if (loginWorking) return
        accountStatus = null
        loginWorking = true
        accountJob = viewModelScope.launch {
            try {
                val cookies = withContext(Dispatchers.IO) { Netease.loginCellphone(phone, country, code) }
                finishNeteaseLogin(cookies, addOnly)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountStatus = error.localizedMessage ?: "手机号登录失败"
            } finally {
                if (isActive) loginWorking = false
            }
        }
    }

    private suspend fun finishNeteaseLogin(cookies: Map<String, String>, addOnly: Boolean) {
        val profile = withContext(Dispatchers.IO) { Netease.account(cookies) } ?: error("登录凭证未通过校验")
        val hadCurrent = profileNickname(selectedProvider) != null
        val activate = !addOnly || !hadCurrent || account?.id == profile.id
        withContext(Dispatchers.IO) { vault.store(cookies, profile, activate) }
        loginUrl = null
        neteaseQrPhase = QrLoginPhase.Idle
        accountStatus = null
        readSavedAccounts()
        if (activate) {
            resetProviderViews(MusicProvider.Netease)
            Netease.session = cookies
            runCatching { showProfile(profile) }.onFailure { error ->
                if (error is CancellationException) throw error
                accountStatus = "已登录，云端歌单加载失败"
            }
        }
        if (addOnly && !hadCurrent) selectProvider(MusicProvider.Netease)
        loginWorking = false
        accountSignInRevision++
    }

    private suspend fun readSavedAccounts() {
        savedMusicAccounts = withContext(Dispatchers.IO) { vault.savedAccounts() }
        val keys = savedMusicAccounts.map { it.provider to it.id }.toSet()
        savedAccountStatuses.keys.retainAll(keys)
    }

    internal suspend fun refreshSavedAccountStatuses(accounts: List<SavedMusicAccount>) {
        for (item in accounts) {
            val key = item.provider to item.id
            val previous = savedAccountStatuses[key]
            savedAccountStatuses[key] = MusicAccountStatus(AccountValidity.Checking, previous?.membership)
            try {
                val status = withContext(Dispatchers.IO) {
                    val credentials = vault.credentialsFor(item)
                    if (credentials.isEmpty()) MusicAccountStatus(AccountValidity.Expired)
                    else {
                        val result = AccountMembership.status(item, credentials)
                        result.takeIf { vault.credentialsFor(item) == credentials }
                    }
                }
                if (status != null && savedMusicAccounts.any { it.provider == item.provider && it.id == item.id }) {
                    savedAccountStatuses[key] = status
                }
            } finally {
                if (savedAccountStatuses[key]?.validity == AccountValidity.Checking) {
                    if (previous != null) savedAccountStatuses[key] = previous else savedAccountStatuses.remove(key)
                }
            }
        }
    }

    internal fun exportMusicAccounts(copy: (String) -> Unit) {
        transferMusicAccounts {
            copy(withContext(Dispatchers.IO) { vault.exportLoginData() })
            "登录数据已复制到剪贴板"
        }
    }

    internal fun importMusicAccounts(value: CharSequence?) {
        transferMusicAccounts {
            val count = withContext(Dispatchers.IO) { vault.importLoginData(value) }
            readSavedAccounts()
            if (count > 0) "已导入 ${count} 个账号，可在列表中切换" else "当前账号已登录，无需重复导入"
        }
    }

    private fun transferMusicAccounts(action: suspend () -> String) {
        if (transferringAccounts || accountSwitchJob?.isActive == true) return
        transferringAccounts = true
        viewModelScope.launch {
            try {
                accountTransferStatus = action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountTransferStatus = error.localizedMessage ?: "处理登录数据失败"
            } finally {
                transferringAccounts = false
            }
        }
    }

    internal fun switchMusicAccount(provider: MusicProvider, id: String?) {
        if (accountSwitchJob?.isActive == true || transferringAccounts) return
        accountSwitchJob = viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.IO) {
                    vault.activate(provider, id)
                    vault.providerSession(provider)
                }
                resetProviderViews(provider)
                if (provider == MusicProvider.Netease) {
                    accountJob?.cancel()
                    Netease.session = session
                    Netease.activeAccountID = null
                    nextNeteaseRenewal = 0
                    account = null
                    accountStatus = null
                    resetSubscriptions(null)
                    refreshDownloadSnapshot()
                    if (session.isNotEmpty()) refreshAccount()
                } else {
                    providerJobs[provider]?.cancel()
                    applyProviderCredentials(provider, session)
                    providerAccounts = providerAccounts - provider
                    if (session.isNotEmpty()) refreshProviderAccount(provider)
                }
                selectProvider(provider)
                accountNavigationRevision++
                readSavedAccounts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                libraryError = "无法切换账号"
            }
        }
    }

    internal fun removeSavedMusicAccount(item: SavedMusicAccount) {
        if (item.active) {
            if (item.provider == MusicProvider.Netease) signOut() else signOutProvider(item.provider)
        } else viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { vault.remove(item.provider, item.id) }
                readSavedAccounts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                accountTransferStatus = "清除登录数据失败"
            }
        }
    }

    private fun resetProviderViews(provider: MusicProvider) {
        libraryUpdateJob?.cancel()
        cloudLibraryUpdating = false
        cloudLibraryStatus = null
        if (playbackQueue.slots.any { it.track.libraryProvider == provider }) {
            qualityCommand?.cancel(false)
            qualityOptionsJob?.cancel()
            qualityTrack = null
            fmMore?.cancel()
            fmSource = null
            personalFmPlaying = false
            controller?.stop()
            controller?.clearMediaItems()
        }
        if (selectedProvider == provider) {
            accountNavigationRevision++
            radioStartJob?.cancel()
            heartbeatJob?.cancel()
            cancelSidebarPlayback()
            clearSearch()
            clearDiscovery()
        }
        collections.keys.filter { it.provider == provider }.forEach {
            collectionJobs.remove(it)?.cancel()
            collections.remove(it)
        }
        clearHomeCatalog(provider)
        if (provider == MusicProvider.Netease) {
            cloudPlaylists = emptyList()
            cloudLikedIDs = emptySet()
            cloudPlaylistsReady = false
        }
        if (provider == MusicProvider.QQ) {
            qqSubscriptionJobs.values.forEach { it.cancel() }
            qqSubscriptionJobs.clear()
            qqSubscriptions.clear()
            qqCloudJob?.cancel()
            qqCloud = QQCloudState()
            updateQQLikedTracks(emptyList())
            homeQQExpired = false
            subscriptionSessionVersion++
        }
        resetListeningPages(provider)
    }

    private suspend fun activateProfile(profile: NeteaseAccount) {
        val scope = profile.id to Netease.session
        if (subscriptionSession != scope) resetSubscriptions(scope)
        account = profile
        Netease.activeAccountID = profile.id
        refreshDownloadSnapshot()
    }

    private suspend fun showProfile(profile: NeteaseAccount) {
        activateProfile(profile)
        accountStatus = "正在载入我的歌单"
        val cookies = Netease.session
        val revision = cloudPlaylistRevision
        val playlists = withContext(Dispatchers.IO) { Netease.userPlaylists(profile.id, cookies) }
        if (account?.id != profile.id || Netease.session != cookies) return
        if (revision == cloudPlaylistRevision) applyCloudPlaylists(playlists)
        accountStatus = if (cloudPlaylists.isEmpty()) "暂无云端歌单" else null
        try {
            val liked = withContext(Dispatchers.IO) { Netease.likedTrackIDs(profile.id, cookies) }
            if (account?.id == profile.id && Netease.session == cookies) cloudLikedIDs = liked
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            cloudLibraryStatus = "网易云喜欢列表加载失败"
        }
    }

    private fun cancelLogin() {
        if (loginWorking) accountJob?.cancel()
        loginUrl = null
        loginWorking = false
        accountStatus = null
        neteaseQrPhase = QrLoginPhase.Idle
    }

    fun refreshCloudPlaylists() {
        if (account != null && !loginWorking) refreshAccount()
    }

    fun signOut() {
        if (selectedProvider == MusicProvider.Netease) cancelSidebarPlayback()
        accountJob?.cancel()
        libraryUpdateJob?.cancel()
        handoffJob?.cancel()
        handoffOffers = emptyList()
        handoffWorking = false
        cloudLibraryUpdating = false
        cloudLibraryStatus = null
        cloudLikedIDs = emptySet()
        accountJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { vault.clear() }
                Netease.session = emptyMap()
                Netease.activeAccountID = null
                account = null
                resetSubscriptions(null)
                refreshDownloadSnapshot()
                cloudPlaylists = emptyList()
                accountStatus = null
                resetProviderViews(MusicProvider.Netease)
                readSavedAccounts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                accountStatus = "清除登录数据失败"
            }
        }
    }

    private fun refreshDownloadSnapshot() {
        val scopes = listOfNotNull(account?.id?.toString(), kugouScope)
        if (scopes != previousDownloadScopes) {
            downloaded = emptyList()
            downloads = emptyMap()
            downloadTasks = emptyList()
            previousDownloadScopes = scopes
        }
        downloadRefresh?.cancel()
        val records = downloadRecords
        downloadRefresh = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val finished = scopes.flatMap(offline::tracks).sortedBy(Track::title)
                val scoped = scopes.flatMap { scope ->
                    val prefix = "${AudioDownloadWorker.TAG}:$scope:"
                    records.mapNotNull { work ->
                        work.tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.let { id ->
                            Triple(id, scope, work)
                        }
                    }
                }
                val byID = scoped.groupBy { it.first }.mapValues { (_, jobs) ->
                    jobs.firstOrNull { !it.third.state.isFinished } ?: jobs.last()
                }
                val finishedIDs = finished.map(Track::id).toSet()
                val tasks = byID.values.mapNotNull { (id, scope, work) ->
                    if (id in finishedIDs || work.state == WorkInfo.State.SUCCEEDED || work.state == WorkInfo.State.CANCELLED) {
                        return@mapNotNull null
                    }
                    val saved = library.preferences.getString("download:${AudioDownloadWorker.name(scope, id)}", null)
                    val track = saved?.let { runCatching { Track.fromJson(org.json.JSONObject(it)) }.getOrNull() }
                        ?: Track(id, id, "", "", null, 0L)
                    track to work
                }.sortedBy { it.first.title }
                Triple(finished, byID.mapValues { it.value.third }, tasks)
            }
            downloaded = result.first
            downloads = result.second
            downloadTasks = result.third
        }
    }

    private fun downloadScope(track: Track): String? = when {
        track.id.toLongOrNull()?.let { it > 0 } == true -> account?.id?.toString()
        track.id.startsWith("kugou:") -> kugouScope
        else -> null
    }

    fun canDownload(track: Track) = downloadScope(track) != null

    fun download(track: Track) = downloadAll(listOf(track))

    fun downloadAll(tracks: List<Track>) {
        val meta = library.preferences.edit()
        val requests = tracks.distinctBy(Track::id).mapNotNull { track ->
            val scope = downloadScope(track) ?: return@mapNotNull null
            if (downloaded.any { it.id == track.id }) return@mapNotNull null
            val name = AudioDownloadWorker.name(scope, track.id)
            val json = track.toJson().toString()
            if (json.toByteArray().size > 8_000) return@mapNotNull null
            meta.putString("download:$name", json)
            val request = OneTimeWorkRequestBuilder<AudioDownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .setInputData(workDataOf("scope" to scope, "track" to json, "quality" to audioQuality.wire))
                .addTag(AudioDownloadWorker.TAG).addTag(name).build()
            name to request
        }
        meta.apply()
        requests.forEach { (name, request) -> work.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request) }
    }

    fun cancelDownload(track: Track) {
        downloadScope(track)?.let { work.cancelUniqueWork(AudioDownloadWorker.name(it, track.id)) }
    }

    fun removeDownload(track: Track) {
        val scope = downloadScope(track) ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { offline.remove(scope, track.id) }
            refreshDownloadSnapshot()
        }
    }

    internal fun discoveryContent(feed: DiscoveryFeed): DiscoveryState =
        discoveryFeeds[feed] ?: DiscoveryState(loading = true)

    internal fun homeAccountState(provider: MusicProvider): HomeAccountState = when {
        provider == MusicProvider.Netease && account == null && accountStatus?.startsWith("登录已失效") == true ->
            HomeAccountState.Expired
        provider == MusicProvider.QQ && homeQQExpired -> HomeAccountState.Expired
        profileNickname(provider) != null -> HomeAccountState.SignedIn
        provider in homeRestoringAccounts -> HomeAccountState.Restoring
        else -> HomeAccountState.Guest
    }

    internal fun loadHomeRecommendations(force: Boolean = false) {
        val provider = selectedProvider
        if (!provider.usesRecommendationHome) return
        val netease = provider == MusicProvider.Netease
        val signedIn = homeAccountState(provider) == HomeAccountState.SignedIn
        val cookies = subscriptionSession?.second.orEmpty()
        // Share one refreshed homepage response across the three NetEase discovery sections.
        val snapshot: Deferred<Map<DiscoveryFeed, DiscoveryState>>? = if (force && netease) viewModelScope.async(Dispatchers.IO) {
            runCatching { NeteaseDiscovery.home(cookies, refresh = true) }.getOrDefault(emptyMap())
        } else null
        for (feed in provider.homeDiscoveryFeeds(songRows = true) + provider.homeDiscoveryFeeds(songRows = false)) {
            if (feed != DiscoveryFeed.Radios || signedIn) loadDiscovery(feed, force, snapshot)
        }
        if (signedIn) {
            loadDiscovery(DiscoveryFeed.Daily, force)
            if (netease) loadHomeRadar(force)
        }
        if (force) loadPersonalSuggestions(force = true)
        loadCharts(provider, force)
        if (force) charts.takeIf { it.firstOrNull()?.provider == provider }?.let { entries ->
            homeChartOrder(entries).take(3).forEach { loadHomeChartPreview(it, force = true) }
        }
        loadExplorePlaylists("新碟", refresh = force, albumPageSize = 20)
        loadExplorePlaylists("热门歌手", refresh = force)
    }

    internal fun loadDiscovery(
        feed: DiscoveryFeed, force: Boolean = false,
        homeSnapshot: Deferred<Map<DiscoveryFeed, DiscoveryState>>? = null,
    ) {
        val provider = selectedProvider
        if (!provider.usesRecommendationHome) return
        val cached = discoveryFeeds[feed]
        if (cached?.loading == true || (!force && cached != null && cached.error == null)) return
        val cookies = subscriptionSession?.second.orEmpty()
        val uid = subscriptionSession?.first
        val qqSession = QQMusic.credentials
        val signedIn = homeAccountState(provider) == HomeAccountState.SignedIn
        val qqLikes = qqLikedTracks.takeIf { provider == MusicProvider.QQ && signedIn }.orEmpty()
        val neteaseLikes = cloudLikedIDs.takeIf { provider == MusicProvider.Netease && signedIn }.orEmpty()
        val seed = current?.takeIf { it.libraryProvider == provider }
        val seeds = if (feed == DiscoveryFeed.LikedSuggestions) {
            val candidates = (if (provider == MusicProvider.Netease) neteaseLikes.toList()
                else qqLikes.mapNotNull { it.providerSongID?.toLongOrNull()?.takeIf { id -> id > 0L } }).distinct().shuffled()
            (candidates.filterNot { it in suggestionSeeds } + candidates.filter { it in suggestionSeeds }).take(3)
        } else emptyList()
        val region = neteaseHomeRegion
        discoveryFeeds[feed] = (cached ?: DiscoveryState()).copy(loading = true, error = null)
        discoveryJobs[feed] = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    fun similarSongs(id: Long): List<Track> =
                        if (provider == MusicProvider.QQ) QQDiscovery.similarSongs(id, qqSession, limit = 12)
                        else NeteaseDiscovery.similarSongs(id, 12, cookies)

                    when {
                        feed == DiscoveryFeed.LikedSuggestions -> {
                            val groups = seeds.map { id ->
                                async { runCatching { similarSongs(id) } }
                            }.map { it.await() }
                            if (groups.isNotEmpty() && groups.all { it.isFailure }) groups.first().getOrThrow()
                            val excluded = if (provider == MusicProvider.QQ) qqLikes.map(Track::id).toSet()
                                else neteaseLikes.map(Long::toString).toSet()
                            DiscoveryState(tracks = NeteaseDiscovery.interleave(groups.mapNotNull { it.getOrNull() }, excluded))
                        }
                        feed == DiscoveryFeed.SongSuggestions -> {
                            val source = seed ?: if (provider == MusicProvider.QQ) {
                                if (signedIn) runCatching { QQLibrary(qqSession).listeningRank(2).firstOrNull()?.track }
                                    .getOrNull() ?: qqLikes.firstOrNull() else null
                            } else {
                                uid?.let { runCatching { NeteaseListening.entries(ListeningPeriod.Week, it, cookies)
                                    .firstOrNull()?.track }.getOrNull() } ?: neteaseLikes.minOrNull()?.let {
                                    runCatching { Netease.songDetails(listOf(it), cookies).firstOrNull() }.getOrNull()
                                }
                            }
                            val id = if (provider == MusicProvider.QQ) source?.providerSongID else source?.id
                            val songs = id?.toLongOrNull()?.takeIf { it > 0L }?.let { similarSongs(it) }.orEmpty()
                            DiscoveryState(tracks = NeteaseDiscovery.interleave(listOf(songs), setOfNotNull(source?.id)), seed = source)
                        }
                        provider == MusicProvider.QQ -> when (feed) {
                            DiscoveryFeed.Daily -> DiscoveryState(tracks = QQDiscovery.daily())
                            DiscoveryFeed.Radio -> QQDiscovery.radar(1).let { (tracks, more) ->
                                DiscoveryState(tracks = tracks, next = if (more) 2 else null)
                            }
                            DiscoveryFeed.Playlists -> DiscoveryState(entries = QQDiscovery.playlists())
                            DiscoveryFeed.Trending -> DiscoveryState(tracks = QQDiscovery.trending(preferAccount = signedIn))
                            DiscoveryFeed.NewSongs -> DiscoveryState(tracks = QQDiscovery.newSongs())
                            DiscoveryFeed.Radios -> DiscoveryState(entries = QQDiscovery.radios())
                            else -> DiscoveryState()
                        }
                        else -> when (feed) {
                            DiscoveryFeed.Daily -> DiscoveryState(tracks = Netease.dailySongs(cookies, refresh = force))
                            DiscoveryFeed.Radio -> DiscoveryState(tracks = Netease.personalRadio(cookies))
                            DiscoveryFeed.RegionalSelection -> DiscoveryState(tracks = NeteaseDiscovery.topSongs(region.id, cookies))
                            DiscoveryFeed.Playlists, DiscoveryFeed.Trending, DiscoveryFeed.Regional -> {
                                val homepage = if (homeSnapshot != null) homeSnapshot.await()[feed]
                                    else runCatching { NeteaseDiscovery.home(cookies, force)[feed] }.getOrNull()
                                homepage ?: when (feed) {
                                    DiscoveryFeed.Playlists -> DiscoveryState(entries = NeteaseDiscovery.recommendedPlaylists(cookies))
                                    DiscoveryFeed.Regional -> {
                                        val batches = NeteaseHomeRegion.entries.filterNot { it == NeteaseHomeRegion.All }.map { area ->
                                            async { runCatching { NeteaseDiscovery.topSongs(area.id, cookies) } }
                                        }.map { it.await() }
                                        if (batches.all { it.isFailure }) batches.first().getOrThrow()
                                        DiscoveryState(tracks = NeteaseDiscovery.interleave(
                                            batches.mapNotNull { it.getOrNull() }, emptySet(), 100,
                                        ))
                                    }
                                    else -> DiscoveryState(tracks = NeteaseDiscovery.topSongs(0, cookies))
                                }
                            }
                            else -> DiscoveryState()
                        }
                    }
                }
                if (isActive && selectedProvider == provider) {
                    if (feed == DiscoveryFeed.LikedSuggestions) suggestionSeeds = seeds
                    discoveryFeeds[feed] = result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isActive) {
                    if (provider == MusicProvider.QQ && error is QQServiceError && QQServiceError.isExpired(error.code)) {
                        homeQQExpired = true
                    }
                    discoveryFeeds[feed] = (cached ?: DiscoveryState())
                        .copy(loading = false, error = error.localizedMessage ?: "推荐加载失败")
                }
            } finally {
                if (isActive) discoveryJobs.remove(feed)
            }
        }
    }

    private fun updateQQLikedTracks(likes: List<Track>) {
        qqLikedTracks = likes
        qqLikedIDs = likes.map(Track::id).toSet()
    }

    internal fun loadPersonalSuggestions(force: Boolean = false) {
        val provider = selectedProvider
        if (!provider.usesRecommendationHome) return
        val signedIn = homeAccountState(provider) == HomeAccountState.SignedIn
        val hasLikes = signedIn && if (provider == MusicProvider.Netease) cloudLikedIDs.isNotEmpty() else qqLikedIDs.isNotEmpty()
        if (hasLikes != suggestionsHaveLikes) {
            if (discoveryJobs[DiscoveryFeed.LikedSuggestions]?.isActive == true) {
                discoveryJobs.remove(DiscoveryFeed.LikedSuggestions)?.cancel()
                discoveryFeeds.remove(DiscoveryFeed.LikedSuggestions)
            }
            suggestionsHaveLikes = hasLikes
            loadDiscovery(DiscoveryFeed.LikedSuggestions, force = true)
        } else if (signedIn) loadDiscovery(DiscoveryFeed.LikedSuggestions, force)
        val song = discoveryFeeds[DiscoveryFeed.SongSuggestions]
        loadDiscovery(DiscoveryFeed.SongSuggestions, force = force ||
            song?.seed == null && (hasLikes || current?.libraryProvider == provider))
    }

    internal fun selectNeteaseRegion(region: NeteaseHomeRegion) {
        if (region == neteaseHomeRegion) return
        discoveryJobs.remove(DiscoveryFeed.RegionalSelection)?.cancel()
        discoveryFeeds.remove(DiscoveryFeed.RegionalSelection)
        neteaseHomeRegion = region
        loadDiscovery(neteaseRegionFeed())
    }

    internal fun neteaseRegionFeed(): DiscoveryFeed =
        if (neteaseHomeRegion == NeteaseHomeRegion.All) DiscoveryFeed.Regional else DiscoveryFeed.RegionalSelection

    internal fun loadQQCategories() {
        if (qqPlaylistCategories.isNotEmpty() || qqCategoriesJob?.isActive == true) return
        qqCategoriesJob = viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { QQDiscovery.categories() } }.getOrNull()?.let { qqPlaylistCategories = it }
        }
    }

    internal fun explorePlaylistContent(category: String): CatalogPageState =
        explorePlaylists[explorePageKey(selectedProvider, category)] ?: CatalogPageState(loading = true)

    internal fun loadExplorePlaylists(
        category: String, more: Boolean = false, refresh: Boolean = false, albumPageSize: Int = 30,
    ) {
        val provider = selectedProvider
        val key = explorePageKey(provider, category)
        val cached = explorePlaylists[key]
        if (cached?.loading == true) return
        if (!refresh && cached != null && (if (more) !cached.canLoadMore else !cached.error)) return
        val restart = refresh || cached?.error == true && !cached.continuing
        val state = cached?.takeUnless { restart } ?: CatalogPageState()
        val continuing = more && state.next != null
        explorePlaylists[key] = (cached ?: state).copy(loading = true, error = false,
            continuing = continuing)
        explorePlaylistJobs[key] = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    when (category) {
                        "新碟" -> if (provider == MusicProvider.QQ) QQDiscovery.newAlbums(state.next?.toInt() ?: 0, limit = albumPageSize)
                            else NeteaseDiscovery.newAlbums(state.next?.toInt() ?: 0, limit = albumPageSize)
                        "热门歌手" -> CatalogPage(
                            (if (provider == MusicProvider.QQ) QQDiscovery.topArtists() else NeteaseDiscovery.topArtists()).shuffled(),
                        )
                        else -> if (provider == MusicProvider.QQ) {
                            val id = category.substringBefore('/').toIntOrNull() ?: error("QQ 音乐分类不存在")
                            QQDiscovery.category(id, state.next?.toInt() ?: 0)
                        } else Netease.explorePlaylists(category, state.next?.toLong() ?: 0L)
                    }
                }
                if (isActive) explorePlaylists[key] = state.append(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isActive) explorePlaylists[key] = (cached ?: state)
                    .copy(loading = false, error = true, continuing = continuing)
            } finally {
                if (isActive) explorePlaylistJobs.remove(key)
            }
        }
    }

    private fun explorePageKey(provider: MusicProvider, category: String) = "${provider.name}/$category"

    private fun clearHomeCatalog(provider: MusicProvider) {
        if (!provider.usesRecommendationHome) return
        for (category in listOf("新碟", "热门歌手")) {
            val key = explorePageKey(provider, category)
            explorePlaylistJobs.remove(key)?.cancel()
            explorePlaylists.remove(key)
        }
    }

    internal fun dislikeDaily(track: Track) {
        val scope = subscriptionSession ?: return
        val feed = DiscoveryFeed.Daily
        val previous = discoveryFeeds[feed] ?: return
        if (track !in previous.tracks || discoveryJobs[feed]?.isActive == true) return
        discoveryJobs[feed] = viewModelScope.launch {
            try {
                val replacement = withContext(Dispatchers.IO) { NeteaseDiscovery.dislike(track, scope.second) }
                if (subscriptionSession == scope) {
                    discoveryFeeds[feed] = previous.copy(tracks = previous.tracks.map { if (it.id == track.id) replacement else it }
                        .distinctBy(Track::id))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (subscriptionSession == scope) discoveryFeeds[feed] = previous.copy(error = error.localizedMessage ?: "推荐反馈失败")
            }
        }
    }

    internal fun startRadio(provider: MusicProvider, guess: Boolean = false) {
        if (selectedProvider != provider || controller == null) return
        heartbeatJob?.cancel()
        if (personalFmPlaying && fmSource == provider && qqGuessRadio == guess) {
            togglePlay()
            return
        }
        radioStartJob?.cancel()
        val netease = subscriptionSession
        val qq = QQCredential.parse(QQMusic.credentials)?.id
        radioStartJob = viewModelScope.launch {
            try {
                val (tracks, more) = withContext(Dispatchers.IO) {
                    when {
                        provider == MusicProvider.Netease -> Netease.personalRadio(netease?.second.orEmpty()) to true
                        guess -> QQDiscovery.guessYouLike() to true
                        else -> QQDiscovery.radar(1)
                    }
                }
                if (selectedProvider != provider || (provider == MusicProvider.Netease && subscriptionSession != netease) ||
                    (provider == MusicProvider.QQ && QQCredential.parse(QQMusic.credentials)?.id != qq)) return@launch
                if (tracks.isEmpty()) playbackError = "暂时没有推荐歌曲"
                else {
                    radioStartJob = null
                    playRadio(tracks, 0, guess, if (provider == MusicProvider.QQ && more && !guess) 2 else null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                playbackError = error.localizedMessage ?: "私人漫游启动失败"
            }
        }
    }

    internal fun playRadio(tracks: List<Track>, index: Int, guess: Boolean = false, page: Int? = discoveryFeeds[DiscoveryFeed.Radio]?.next) {
        if (index !in tracks.indices || controller == null) return
        play(tracks, index)
        fmSource = selectedProvider
        fmPage = page
        qqGuessRadio = guess
        nextRadioFetch = 0
        personalFmPlaying = true
        controller?.let(::refillRadio)
    }

    private fun refillRadio(player: Player) {
        val source = fmSource ?: return
        if (!personalFmPlaying || fmMore?.isActive == true || player.mediaItemCount - player.currentMediaItemIndex > 2 ||
            SystemClock.elapsedRealtime() < nextRadioFetch) return
        val cookie = Netease.session
        val qq = QQMusic.credentials["uin"]
        val page = fmPage
        val guess = qqGuessRadio
        if (source == MusicProvider.QQ && page == null && !guess) return
        fmMore = viewModelScope.launch {
            try {
                val (tracks, more) = withContext(Dispatchers.IO) {
                    when {
                        source == MusicProvider.Netease -> Netease.personalRadio(cookie) to true
                        guess -> QQDiscovery.guessYouLike() to true
                        else -> QQDiscovery.radar(requireNotNull(page))
                    }
                }
                if (!personalFmPlaying || fmSource != source || (source == MusicProvider.QQ && QQMusic.credentials["uin"] != qq) ||
                    (source == MusicProvider.Netease && Netease.session != cookie)) return@launch
                if (source == MusicProvider.QQ && !guess) fmPage = if (more && requireNotNull(page) < 100) page + 1 else null
                val active = controller ?: return@launch
                val queued = playbackQueue.slots.map { it.track.id }.toSet()
                val fresh = tracks.filterNot { it.id in queued }
                nextRadioFetch = SystemClock.elapsedRealtime() + if (fresh.isEmpty()) 5_000 else 1_000
                if (fresh.isNotEmpty()) {
                    active.addMediaItems(fresh.map(Track::mediaItem))
                    if (active.playbackState == Player.STATE_ENDED) {
                        active.seekToDefaultPosition((active.mediaItemCount - fresh.size).coerceAtLeast(0))
                        active.prepare()
                        active.play()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                nextRadioFetch = SystemClock.elapsedRealtime() + 10_000
                playbackError = "私人漫游暂时无法加载下一批歌曲"
            }
        }
    }

    internal fun trashRadioSong() {
        val scope = subscriptionSession ?: return
        val track = current?.takeIf { personalFmPlaying && fmSource == MusicProvider.Netease } ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { NeteaseDiscovery.trash(track, scope.second) }
                if (current?.id == track.id && subscriptionSession == scope && personalFmPlaying) next()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                playbackError = error.localizedMessage ?: "私人漫游反馈失败"
            }
        }
    }

    internal fun startHomeHeartbeat() {
        if (selectedProvider != MusicProvider.Netease || subscriptionSession == null) return
        val seed = cloudLikedIDs.randomOrNull()
        val playlist = cloudPlaylists.firstOrNull(CatalogEntry::likedList)
        when {
            seed == null -> playbackError = "先收藏一些喜欢的歌曲吧"
            playlist == null -> playbackError = "正在加载你喜欢的音乐，请稍后重试"
            else -> playHeartbeat(playlist, seed)
        }
    }

    internal fun playHeartbeat(entry: CatalogEntry, track: Track) {
        track.id.toLongOrNull()?.let { playHeartbeat(entry, it) }
    }

    private fun playHeartbeat(entry: CatalogEntry, seed: Long) {
        val scope = subscriptionSession ?: return
        if (!entry.likedList || entry.provider != MusicProvider.Netease) return
        if (controller == null) {
            playbackError = "播放器正在连接，请稍后重试"
            return
        }
        radioStartJob?.cancel()
        heartbeatJob?.cancel()
        heartbeatJob = viewModelScope.launch {
            try {
                val songs = withContext(Dispatchers.IO) { NeteaseDiscovery.heartbeat(seed, entry, scope.second) }
                if (subscriptionSession != scope) return@launch
                if (songs.isEmpty()) playbackError = "心动模式暂时不可用"
                else {
                    heartbeatJob = null
                    play(songs, 0, source = entry.id)
                    android.widget.Toast.makeText(app, "已开启心动模式", android.widget.Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                playbackError = error.localizedMessage ?: "心动模式加载失败"
            }
        }
    }

    internal fun subscriptionContent(kind: CatalogKind): DiscoveryState =
        if (selectedProvider == MusicProvider.QQ) qqSubscriptions[kind] ?: DiscoveryState(loading = profileNickname(MusicProvider.QQ) != null)
        else subscriptions[kind] ?: DiscoveryState(loading = account != null)

    private fun clearDiscovery() {
        discoveryJobs.values.forEach(Job::cancel)
        discoveryJobs.clear()
        discoveryFeeds.clear()
        homePreviewJobs.values.forEach(Job::cancel)
        homePreviewJobs.clear()
        homePreviews.clear()
        radarJob?.cancel()
        radarJob = null
        radarFetchedAt = 0L
        homeRadar = DiscoveryState(loading = true)
        likedCoverJob?.cancel()
        likedCoverJob = null
        likedCoverIds = null
        homeLikedCovers = emptyList()
        suggestionsHaveLikes = null
        suggestionSeeds = emptyList()
    }

    private fun resetSubscriptions(session: Pair<Long, Map<String, String>>?) {
        if (selectedProvider == MusicProvider.Netease) clearDiscovery()
        clearHomeCatalog(MusicProvider.Netease)
        subscriptionJobs.values.forEach { it.cancel() }
        subscriptionJobs.clear()
        subscriptions.clear()
        resetListeningPages(MusicProvider.Netease)
        listeningStatisticsJob?.cancel()
        listeningStatisticsJob = null
        listeningStatistics = null
        cloudPlaylistRevision += 1
        cloudPlaylistsReady = false
        cloudPlaylists = emptyList()
        musicCloudJob?.cancel()
        musicCloudJob = null
        musicCloud = MusicCloudState()
        if (subscriptionSession != session) neteaseCommentsRevision += 1
        subscriptionSession = session
        subscriptionSessionVersion += 1
    }

    private fun resetListeningPages(provider: MusicProvider) {
        ListeningPeriod.entries.forEach { period ->
            val key = provider to period
            listeningJobs.remove(key)?.cancel()
            listeningPages.remove(key)
        }
    }

    internal fun listeningContent(period: ListeningPeriod): ListeningState =
        listeningPages[selectedProvider to period] ?: ListeningState()

    internal fun loadListening(period: ListeningPeriod, refresh: Boolean = false) {
        val provider = selectedProvider
        val netease = provider == MusicProvider.Netease
        val scope = subscriptionSession.takeIf { netease }
        val credentials = if (netease) emptyMap() else recentPlayCredentials(provider)
        val qqRank = provider == MusicProvider.QQ && period != ListeningPeriod.Recent
        if (scope == null && (netease || !qqRank && period != ListeningPeriod.Recent || credentials.isEmpty())) return
        val key = provider to period
        val existing = listeningPages[key]
        val now = android.os.SystemClock.elapsedRealtime()
        if (!refresh && existing != null && (existing.loading || !existing.error && now - existing.loadedAt < 60_000)) return
        listeningJobs.remove(key)?.cancel()
        val entries = existing?.entries.orEmpty()
        listeningPages[key] = ListeningState(entries)
        fun isCurrent() = if (netease) subscriptionSession == scope else recentPlayCredentials(provider) == credentials
        listeningJobs[key] = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    when (provider) {
                        MusicProvider.Netease -> requireNotNull(scope).let { NeteaseListening.entries(period, it.first, it.second) }
                        MusicProvider.Kugou -> Kugou.recentPlays(credentials)
                        MusicProvider.Qishui -> Qishui.recentPlays(credentials)
                        MusicProvider.Bodian -> Bodian.recentPlays(credentials)
                        MusicProvider.QQ -> if (qqRank) QQLibrary(credentials).listeningRank(if (period == ListeningPeriod.Week) 2 else 4)
                            else emptyList()
                    }
                }
                if (isCurrent()) {
                    listeningPages[key] = ListeningState(result, loading = false,
                        loadedAt = android.os.SystemClock.elapsedRealtime())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) listeningPages[key] = ListeningState(entries, loading = false, error = true)
            }
        }
        if (period != ListeningPeriod.Recent) loadListeningStatistics(refresh)
    }

    internal fun loadListeningStatistics(refresh: Boolean = false) {
        val scope = subscriptionSession ?: return
        if (listeningStatisticsJob?.isActive == true || (!refresh && listeningStatistics != null)) return
        listeningStatisticsJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { NeteaseListening.stats(scope.first, scope.second) }
                if (subscriptionSession == scope) listeningStatistics = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Some accounts hide profile statistics while still allowing their listening ranking.
            }
        }
    }

    internal fun loadMusicCloud(refresh: Boolean = false) {
        val scope = subscriptionSession ?: return
        if (!refresh && (musicCloud.loading || musicCloud.snapshot != null && !musicCloud.error)) return
        musicCloudJob?.cancel()
        musicCloud = musicCloud.copy(loading = true, error = false)
        musicCloudJob = viewModelScope.launch {
            try {
                val snapshot = withContext(Dispatchers.IO) { NeteaseCloud.list(scope.first, scope.second) }
                if (subscriptionSession == scope) musicCloud = MusicCloudState(snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (subscriptionSession == scope) musicCloud = musicCloud.copy(loading = false, error = true)
            } finally {
                if (isActive && subscriptionSession == scope && musicCloud.loading) {
                    musicCloud = musicCloud.copy(loading = false)
                }
            }
        }
    }

    internal fun deleteMusicCloudSong(song: CloudSong) {
        if (musicCloud.snapshot?.songs?.contains(song) != true) return
        updateCloudLibrary("已从网易云盘删除") { _, cookies ->
            NeteaseCloud.delete(song.cloudId, cookies)
            val apply: () -> Unit = {
                val snapshot = musicCloud.snapshot
                musicCloud = musicCloud.copy(snapshot = snapshot?.copy(
                    songs = snapshot.songs.filterNot { it.cloudId == song.cloudId },
                ))
                loadMusicCloud(refresh = true)
            }
            apply
        }
    }

    internal fun uploadMusicCloud(uris: List<Uri>) {
        val files = uris.distinct()
        if (files.isEmpty()) return
        updateCloudLibrary(null) { profile, cookies ->
            var uploaded = 0
            for (file in files) {
                try {
                    NeteaseCloud.upload(app, file, profile.id, cookies)
                    uploaded += 1
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Continue the other files selected in this batch.
                }
            }
            val apply: () -> Unit = {
                if (uploaded > 0) loadMusicCloud(refresh = true)
                cloudLibraryStatus = when (uploaded) {
                    0 -> "上传失败，请检查音频文件、云盘容量或网络后重试"
                    files.size -> "已上传 ${uploaded} 首到网易云盘"
                    else -> "已上传 ${uploaded} 首，${files.size - uploaded} 首上传失败"
                }
            }
            apply
        }
    }

    internal fun loadSubscriptions(kind: CatalogKind, refresh: Boolean = false) {
        if (selectedProvider == MusicProvider.QQ) {
            val session = QQMusic.credentials.takeIf { QQCredential.parse(it) != null } ?: return
            val existing = qqSubscriptions[kind]
            if (existing != null && (existing.loading || !refresh && existing.error == null)) return
            qqSubscriptions[kind] = DiscoveryState(entries = existing?.entries.orEmpty(), loading = true)
            qqSubscriptionJobs[kind] = viewModelScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { QQLibrary(session).subscriptions(kind) }
                    qqSubscriptions[kind] = DiscoveryState(entries = result)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    qqSubscriptions[kind] = DiscoveryState(entries = existing?.entries.orEmpty(), error = error.localizedMessage ?: "收藏读取失败")
                }
            }
            return
        }
        val scope = subscriptionSession ?: return
        val current = subscriptions[kind]
        if (current != null && (current.loading || (!refresh && current.error == null))) return
        val cached = current?.entries.orEmpty()
        subscriptions[kind] = DiscoveryState(entries = cached, loading = true)
        subscriptionJobs[kind] = viewModelScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) { Netease.subscriptions(kind, scope.second) }
                if (subscriptionSession == scope) subscriptions[kind] = DiscoveryState(entries = entries)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (subscriptionSession == scope) {
                    subscriptions[kind] = DiscoveryState(entries = cached, error = "网易云收藏列表加载失败")
                }
            }
        }
    }

    internal fun toggleSubscription(entry: CatalogEntry) {
        if (entry.provider == MusicProvider.QQ) {
            val current = qqSubscriptions[entry.kind]?.takeIf { !it.loading && it.error == null } ?: return
            val target = current.entries.none { it.matches(entry) }
            updateQQLibrary(if (target) "已添加收藏" else "已移除收藏") { api ->
                api.setSubscription(entry, target)
                val entries = api.subscriptions(entry.kind)
                val apply: () -> Unit = {
                    qqSubscriptionJobs.remove(entry.kind)?.cancel()
                    qqSubscriptions[entry.kind] = DiscoveryState(entries = entries)
                }
                apply
            }
            return
        }
        if (account == null || cloudLibraryUpdating || entry.provider != MusicProvider.Netease) return
        val current = subscriptions[entry.kind]?.takeIf { !it.loading && it.error == null } ?: return
        val saved = current.entries.none { it.id == entry.id }
        val success = when (entry.kind) {
            CatalogKind.Albums -> if (saved) "已收藏专辑" else "已取消收藏专辑"
            CatalogKind.Artists -> if (saved) "已关注歌手" else "已取消关注歌手"
            else -> return
        }
        updateCloudLibrary(success) { _, cookies ->
            Netease.setSubscription(entry, saved, cookies)
            val apply: () -> Unit = {
                // A concurrent refresh could contain an older server snapshot.
                subscriptionJobs.remove(entry.kind)?.cancel()
                val entries = subscriptions[entry.kind]?.entries ?: current.entries
                val remaining = entries.filterNot { it.id == entry.id }
                subscriptions[entry.kind] = DiscoveryState(entries = if (saved) listOf(entry) + remaining else remaining)
            }
            apply
        }
    }

    fun toggleCloudLike(track: Track) {
        if (track.id.startsWith("qq:")) {
            val target = track.id !in qqLikedIDs
            updateQQLibrary("已更新 QQ 音乐喜欢列表") { api ->
                api.like(track, target)
                val likes = api.likedSongs()
                val apply: () -> Unit = {
                    updateQQLikedTracks(likes)
                    collections.keys.filter { it.provider == MusicProvider.QQ && it.likedList }.forEach { loadCollection(it, refresh = true) }
                }
                apply
            }
            return
        }
        val id = track.id.toLongOrNull() ?: return
        val liked = id !in cloudLikedIDs
        updateCloudLibrary("已更新网易云喜欢列表") { _, cookies ->
            Netease.likeTrack(id, liked, cookies)
            val apply: () -> Unit = { if (liked) cloudLikedIDs = cloudLikedIDs + id else cloudLikedIDs = cloudLikedIDs - id }
            apply
        }
    }

    internal fun canSubscribePlaylist(entry: CatalogEntry): Boolean =
        entry.provider in listOf(MusicProvider.Netease, MusicProvider.QQ) && entry.kind == CatalogKind.Playlists && !entry.isChart &&
            !entry.owned && !entry.likedList && accountPlaylists(entry.provider).none { it.id == entry.id && (it.owned || it.likedList) }

    internal fun isPlaylistSubscribed(entry: CatalogEntry): Boolean =
        accountPlaylists(entry.provider).any { it.id == entry.id && !it.owned }

    internal fun togglePlaylistSubscription(entry: CatalogEntry) {
        if (entry.provider == MusicProvider.QQ) {
            if (!canSubscribePlaylist(entry)) return
            val target = !isPlaylistSubscribed(entry)
            updateQQPlaylists(if (target) "已收藏歌单" else "已取消收藏歌单") { it.setSubscription(entry, target) }
            return
        }
        if (!cloudPlaylistsReady || !canSubscribePlaylist(entry)) return
        val save = !isPlaylistSubscribed(entry)
        updateCloudLibrary(if (save) "已收藏网易云歌单" else "已取消收藏歌单") { _, cookies ->
            Netease.subscribePlaylist(entry.id, save, cookies)
            val apply: () -> Unit = {
                val remaining = cloudPlaylists.filterNot { it.id == entry.id }
                applyCloudPlaylists(if (save) listOf(entry) + remaining else remaining)
            }
            apply
        }
    }

    private fun applyCloudPlaylists(entries: List<CatalogEntry>) {
        cloudPlaylists = entries
        cloudPlaylistRevision += 1
        cloudPlaylistsReady = true
    }

    fun createCloudPlaylist(name: String, isPrivate: Boolean, provider: MusicProvider = selectedProvider) {
        val title = name.trim()
        if (title.isEmpty() || title.length > 100) return
        if (provider == MusicProvider.QQ) {
            updateQQPlaylists("已创建歌单") { it.create(title, isPrivate) }
            return
        }
        updateCloudLibrary("已创建歌单") { profile, cookies ->
            Netease.createPlaylist(title, isPrivate, cookies)
            val entries = Netease.userPlaylists(profile.id, cookies)
            val apply: () -> Unit = { applyCloudPlaylists(entries) }
            apply
        }
    }

    fun deleteCloudPlaylist(entry: CatalogEntry, onDeleted: (CatalogEntry) -> Unit) {
        if (!canEditPlaylist(entry)) return
        if (entry.provider == MusicProvider.QQ) {
            updateQQPlaylists("已删除歌单", after = { onDeleted(entry) }) { it.delete(entry.id) }
            return
        }
        updateCloudLibrary("已删除歌单") { profile, cookies ->
            Netease.deletePlaylist(entry.id, cookies)
            val entries = Netease.userPlaylists(profile.id, cookies)
            val apply: () -> Unit = {
                applyCloudPlaylists(entries)
                onDeleted(entry)
            }
            apply
        }
    }

    fun changeCloudPlaylist(entry: CatalogEntry, track: Track, add: Boolean) {
        if (!canEditPlaylist(entry)) return
        if (entry.provider == MusicProvider.QQ) {
            if (!track.id.startsWith("qq:")) return
            updateQQPlaylists(if (add) "已加入歌单" else "已移除歌曲", after = {
                collections.keys.filter { it.matches(entry) }.forEach { loadCollection(it, refresh = true) }
            }) { it.updateSongs(entry.id, track, add) }
            return
        }
        val id = track.id.toLongOrNull() ?: return
        updateCloudLibrary(if (add) "已加入歌单" else "已移除歌曲") { _, cookies ->
            Netease.playlistTrack(entry.id, id, add, cookies)
            val apply: () -> Unit = {
                collections.keys.filter { it.matches(entry) }.forEach { loadCollection(it, refresh = true) }
            }
            apply
        }
    }

    internal fun accountPlaylists(provider: MusicProvider): List<CatalogEntry> =
        if (provider == MusicProvider.Netease) cloudPlaylists else providerAccounts[provider]?.playlists.orEmpty()

    internal fun canEditPlaylist(entry: CatalogEntry) =
        entry.provider in listOf(MusicProvider.Netease, MusicProvider.QQ) && profileNickname(entry.provider) != null &&
            entry.owned && !entry.likedList && accountPlaylists(entry.provider).any { it.id == entry.id && it.owned }

    internal fun renameQQPlaylist(entry: CatalogEntry, name: String) {
        if (entry.provider != MusicProvider.QQ || !canEditPlaylist(entry)) return
        updateQQPlaylists("已修改歌单", after = { loadCollection(entry, refresh = true) }) { it.rename(entry.id, name) }
    }

    private fun updateQQPlaylists(success: String, after: () -> Unit = {}, write: suspend (QQLibrary) -> Unit) =
        updateQQLibrary(success) { api ->
            write(api)
            val playlists = api.playlists()
            val apply: () -> Unit = {
                updateProviderAccount(MusicProvider.QQ) { it.copy(playlists = playlists) }
                after()
            }
            apply
        }

    private fun updateQQLibrary(success: String, operation: suspend (QQLibrary) -> (() -> Unit)) {
        val session = QQMusic.credentials
        val identity = QQCredential.parse(session)?.id ?: return
        if (cloudLibraryUpdating) return
        cloudLibraryStatus = null
        cloudLibraryUpdating = true
        libraryUpdateJob = viewModelScope.launch {
            try {
                val apply = withContext(Dispatchers.IO) { operation(QQLibrary(session)) }
                if (QQCredential.parse(QQMusic.credentials)?.id == identity) {
                    apply()
                    cloudLibraryStatus = success
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                cloudLibraryStatus = error.localizedMessage ?: "QQ 音乐曲库操作失败"
            } finally {
                if (isActive) cloudLibraryUpdating = false
            }
        }
    }

    internal fun loadQQCloud(refresh: Boolean = false) {
        val session = QQMusic.credentials.takeIf { QQCredential.parse(it) != null } ?: return
        if (qqCloud.loading || !refresh && qqCloud.files.isNotEmpty()) return
        qqCloud = qqCloud.copy(loading = true, error = false)
        qqCloudJob = viewModelScope.launch {
            try {
                qqCloud = QQCloudState(withContext(Dispatchers.IO) { QQLibrary(session).cloud() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                qqCloud = qqCloud.copy(loading = false, error = true)
            }
        }
    }

    private fun updateCloudLibrary(
        success: String?, operation: suspend (NeteaseAccount, Map<String, String>) -> (() -> Unit),
    ) {
        val profile = account ?: return
        val cookies = Netease.session
        if (cookies.isEmpty() || cloudLibraryUpdating) return
        cloudLibraryStatus = null
        cloudLibraryUpdating = true
        libraryUpdateJob = viewModelScope.launch {
            try {
                val apply = withContext(Dispatchers.IO) { operation(profile, cookies) }
                if (account?.id == profile.id && Netease.session == cookies) {
                    cloudLibraryStatus = success
                    apply()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                cloudLibraryStatus = error.localizedMessage ?: "操作失败"
            } finally {
                if (isActive) cloudLibraryUpdating = false
            }
        }
    }

    internal fun homeChartsLoading(): Boolean = chartProvider != selectedProvider || loadingCharts

    fun loadCharts(provider: MusicProvider, force: Boolean = false) {
        if (!provider.hasCharts) {
            chartJob?.cancel()
            charts = emptyList()
            loadingCharts = false
            chartError = false
            chartProvider = null
            return
        }
        val sameProvider = chartProvider == provider
        if (sameProvider && (chartJob?.isActive == true || !force && charts.isNotEmpty())) return
        chartJob?.cancel()
        previewJob?.cancel()
        previewEntry = null
        chartPreview = DiscoveryState()
        chartProvider = provider
        if (!sameProvider) charts = emptyList()
        chartError = false
        loadingCharts = true
        chartJob = viewModelScope.launch {
            try {
                charts = withContext(Dispatchers.IO) {
                    when (provider) {
                        MusicProvider.Netease -> Netease.charts()
                        MusicProvider.Bodian -> Bodian.charts()
                        MusicProvider.Qishui -> Qishui.charts()
                        MusicProvider.QQ -> QQMusic.charts()
                        MusicProvider.Kugou -> Kugou.charts()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                chartError = true
            } finally {
                if (isActive) loadingCharts = false
            }
        }
    }

    private fun loadHomeRadar(force: Boolean) {
        val scope = subscriptionSession ?: return
        if (radarJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (!force && radarFetchedAt != 0L && now - radarFetchedAt < 300_000L) return
        val previous = homeRadar
        homeRadar = previous.copy(loading = true, error = null)
        radarJob = viewModelScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) { Netease.radarPlaylists(scope.second) }
                homeRadar = DiscoveryState(entries = entries)
                radarFetchedAt = SystemClock.elapsedRealtime()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                homeRadar = previous.copy(loading = false, error = "雷达歌单加载失败")
            }
        }
    }

    internal fun loadHomeLikedCovers(force: Boolean = false) {
        val scope = subscriptionSession ?: return
        if (selectedProvider != MusicProvider.Netease) return
        val ids = cloudLikedIDs
        if (!force && likedCoverIds == ids) return
        likedCoverJob?.cancel()
        likedCoverIds = ids
        if (ids.isEmpty()) {
            homeLikedCovers = emptyList()
            return
        }
        val sample = ids.shuffled().take(24)
        likedCoverJob = viewModelScope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) { Netease.songDetails(sample, scope.second) }
                homeLikedCovers = tracks.shuffled().filter { it.id.toLongOrNull() in cloudLikedIDs }
                    .mapNotNull(Track::artwork).distinct()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                likedCoverIds = null
            }
        }
    }

    internal fun homeChartPreview(entry: CatalogEntry): DiscoveryState =
        homePreviews[entry.id] ?: DiscoveryState(loading = true)

    internal fun loadHomeChartPreview(entry: CatalogEntry, force: Boolean = false) {
        if (entry.provider != selectedProvider || homePreviewJobs[entry.id]?.isActive == true) return
        val cached = homePreviews[entry.id]
        if (!force && cached != null) return
        val cookies = subscriptionSession?.second.orEmpty()
        homePreviews[entry.id] = (cached ?: DiscoveryState()).copy(loading = true, error = null)
        homePreviewJobs[entry.id] = viewModelScope.launch {
            try {
                val details = withContext(Dispatchers.IO) {
                    if (entry.provider == MusicProvider.Netease) Netease.chartPreview(entry.id, cookies) { ensureActive() }
                    else QQMusic.chartDetails(entry.id, limit = 10)
                }
                homePreviews[entry.id] = DiscoveryState(tracks = details.tracks, ranks = details.ranks)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                homePreviews[entry.id] = (cached ?: DiscoveryState()).copy(loading = false, error = "榜单歌曲加载失败")
            } finally {
                if (isActive) homePreviewJobs.remove(entry.id)
            }
        }
    }

    fun loadChartPreview(entry: CatalogEntry) {
        if (entry == previewEntry && chartPreview.error == null) return
        previewJob?.cancel()
        previewEntry = entry
        chartPreview = DiscoveryState(loading = true)
        previewJob = viewModelScope.launch {
            try {
                val details = detailsFor(entry)
                chartPreview = DiscoveryState(tracks = details.tracks, ranks = details.ranks)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                chartPreview = DiscoveryState(error = "曲目加载失败")
            }
        }
    }

    private suspend fun detailsFor(entry: CatalogEntry): CollectionDetails = withContext(Dispatchers.IO) {
        when (entry.provider) {
            MusicProvider.Netease -> Netease.collectionDetails(entry) { ensureActive() }
            MusicProvider.Bodian -> CollectionDetails(Bodian.collection(entry))
            MusicProvider.Kugou -> CollectionDetails(Kugou.collection(entry))
            MusicProvider.Qishui -> CollectionDetails(Qishui.collection(entry))
            MusicProvider.QQ -> when {
                entry.isChart -> QQMusic.chartDetails(entry.id)
                entry.isRadio -> CollectionDetails(QQDiscovery.radioTracks(entry.id), title = entry.title)
                entry.kind == CatalogKind.Playlists -> QQLibrary().playlist(entry)
                else -> CollectionDetails(QQMusic.collection(entry))
            }
        }
    }

    internal fun collectionContent(entry: CatalogEntry): CollectionState =
        collections[entry] ?: CollectionState(loading = true)

    internal fun retainCollections(entries: Set<CatalogEntry>) {
        (collections.keys - entries).forEach { old ->
            collectionJobs.remove(old)?.cancel()
            collections.remove(old)
        }
        (artistAlbums.keys - entries).forEach { old ->
            artistAlbumJobs.remove(old)?.cancel()
            artistAlbums.remove(old)
        }
        entries.forEach { entry ->
            loadCollection(entry)
            if (entry.hasArtistDiscography) loadArtistAlbums(entry)
        }
    }

    internal fun artistAlbumContent(entry: CatalogEntry): CatalogPageState =
        artistAlbums[entry] ?: CatalogPageState(loading = true)

    internal fun loadArtistAlbums(entry: CatalogEntry, more: Boolean = false) {
        if (!entry.hasArtistDiscography) return
        val cached = artistAlbums[entry]
        if (cached != null && (!more || !cached.canLoadMore)) return
        val state = cached ?: CatalogPageState()
        val next = state.next
        artistAlbums[entry] = state.copy(loading = true, error = false)
        artistAlbumJobs[entry] = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    when (entry.provider) {
                        MusicProvider.Netease -> Netease.artistAlbumPage(entry.id, next?.toInt() ?: 0)
                        MusicProvider.QQ -> QQMusic.artistAlbumPage(entry, next?.toInt() ?: 0)
                        MusicProvider.Qishui -> Qishui.artistAlbumPage(entry, next.orEmpty())
                        MusicProvider.Bodian -> Bodian.artistAlbumPage(entry.id, next?.toInt() ?: 1)
                        MusicProvider.Kugou -> CatalogPage(Kugou.artistAlbums(entry))
                    }
                }
                artistAlbums[entry] = state.append(page)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                artistAlbums[entry] = state.copy(error = true)
            } finally {
                if (isActive) artistAlbumJobs.remove(entry)
            }
        }
    }

    internal fun loadCollection(entry: CatalogEntry, refresh: Boolean = false) {
        if (!refresh && entry in collections) return
        collectionJobs.remove(entry)?.cancel()
        val cached = collections[entry] ?: CollectionState()
        collections[entry] = cached.copy(loading = true, error = null)
        collectionJobs[entry] = viewModelScope.launch {
            try {
                collections[entry] = CollectionState(details = detailsFor(entry))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                collections[entry] = cached.copy(loading = false, error = error.localizedMessage ?: "曲目加载失败")
            } finally {
                if (isActive) collectionJobs.remove(entry)
            }
        }
    }

    internal fun playSidebarPlaylist(entry: CatalogEntry) {
        if (entry.provider != selectedProvider || profilePlaylists().none { it.matches(entry) }) return
        val cached = collections[entry]?.tracks.orEmpty()
        if (cached.isNotEmpty()) {
            play(cached, 0)
            return
        }
        sidebarPlaybackJob?.cancel()
        val queueRevision = playbackQueue.generation
        val playingTrack = current?.id
        sidebarPlaybackJob = viewModelScope.launch {
            try {
                val tracks = detailsFor(entry).tracks
                if (selectedProvider != entry.provider || profilePlaylists().none { it.matches(entry) } ||
                    playbackQueue.generation != queueRevision || current?.id != playingTrack) return@launch
                sidebarPlaybackJob = null
                if (tracks.isNotEmpty()) play(tracks, 0) else playbackError = "歌单暂无歌曲"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                playbackError = "歌单加载失败"
            } finally {
                if (isActive) sidebarPlaybackJob = null
            }
        }
    }

    fun play(tracks: List<Track>, index: Int, source: Long = 0) {
        if (index !in tracks.indices) return
        heartbeatJob?.cancel()
        radioStartJob?.cancel()
        fmMore?.cancel()
        personalFmPlaying = false
        fmSource = null
        cancelSidebarPlayback()
        val player = controller ?: run { playbackError = "播放器正在连接，请稍后重试"; return }
        playbackError = null
        player.setMediaItems(tracks.map { if (source > 0) it.mediaItemFrom(source) else it.mediaItem() }, index, 0)
        player.prepare()
        player.play()
    }

    private fun cancelSidebarPlayback() {
        sidebarPlaybackJob?.cancel()
        sidebarPlaybackJob = null
    }

    fun togglePlay() {
        val player = controller ?: return
        if (player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED) {
            player.pause()
        } else {
            if (player.playerError != null) {
                val index = player.currentMediaItemIndex
                val position = if (playingPreview) 0L else player.contentPosition
                val track = player.currentMediaItem?.track()
                if (track != null && track.localUri == null) {
                    player.replaceMediaItem(index, track.mediaItem())
                    player.seekTo(index, position)
                }
            }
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

    fun playNext(track: Track) {
        val player = controller ?: return
        if (player.mediaItemCount == 0) play(listOf(track), 0)
        else player.addMediaItem((player.currentMediaItemIndex + 1).coerceIn(0, player.mediaItemCount), track.mediaItem())
    }

    internal fun moveInQueue(snapshot: PlaybackQueue, from: Int, to: Int) {
        val move = snapshot.move(from, to, playbackQueue.generation) ?: return
        val player = controller ?: return
        if (move.from in 0 until player.mediaItemCount && move.to in 0 until player.mediaItemCount) {
            player.moveMediaItem(move.from, move.to)
        }
    }

    fun removeFromQueue(index: Int) { controller?.removeMediaItem(index) }

    fun changeLyricOffset(milliseconds: Long) {
        val id = current?.id ?: return
        lyricOffset = milliseconds.coerceIn(-15_000L, 15_000L)
        val editor = library.preferences.edit()
        if (lyricOffset == 0L) editor.remove("lyric-offset:$id") else editor.putLong("lyric-offset:$id", lyricOffset)
        editor.apply()
    }

    fun changePlayerLyrics(value: Boolean) {
        if (showPlayerLyrics == value) return
        showPlayerLyrics = value
        library.preferences.edit().putBoolean("player-lyrics-visible", value).apply()
    }

    fun changeLyricTranslation(value: Boolean) {
        showTranslation = value
        library.preferences.edit().putBoolean("lyrics-translation", value).putBoolean("sync-translation-dirty", true).apply()
    }

    fun changeLyricRomanization(value: Boolean) {
        showRomanization = value
        library.preferences.edit().putBoolean("lyrics-romanization", value).apply()
    }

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

    internal fun commentsStore(track: Track): SongCommentsStore {
        val provider = requireNotNull(track.playbackProvider)
        val session = commentsSession(provider)
        val previous = songComments?.takeIf { it.trackId == track.id }
        if (previous != null && previous.session.matches(session)) return previous
        songComments?.close()
        val previousSort = previous?.sort ?: SongCommentSort.Hot
        val composer = previous?.takeIf { session.accountId != null && it.session.accountId == session.accountId }
        return SongCommentsStore(track, session, previousSort, viewModelScope) {
            current?.id == track.id && commentsSession(provider).matches(session)
        }.also { store ->
            songComments = store
            if (composer != null) {
                store.edit(composer.draft)
                composer.replyingTo?.let(store::reply)
            }
        }
    }

    private fun commentsSession(provider: MusicProvider): SongCommentsSession = when (provider) {
        MusicProvider.Netease -> {
            val verified = subscriptionSession?.takeIf { it.first == account?.id && it.second == Netease.session }
            SongCommentsSession(verified?.first?.toString(), verified?.second.orEmpty(), neteaseCommentsRevision)
        }
        MusicProvider.Qishui -> SongCommentsSession(null, Qishui.credentials, qishuiCommentsRevision)
        else -> SongCommentsSession(null, emptyMap())
    }

    var lyricSource by mutableStateOf(LyricSource.Automatic)
        private set

    internal fun lyricsFor(track: Track?): List<LyricLine> =
        if (track != null && lyricTrack == track.id) lyrics else emptyList()

    internal fun lyricsResolvedFor(track: Track?) = lyricTrack == track?.id && !loadingLyrics

    fun changeLyricSource(track: Track, source: LyricSource) {
        if (current?.id != track.id || lyricSource == source) return
        library.preferences.edit().putString("lyric-source:${track.id}", source.name).apply()
        loadLyrics(track, retry = true)
    }

    fun loadLyrics(track: Track?, retry: Boolean = false) {
        if (lyricTrack == track?.id && !retry) return
        val changed = lyricTrack != track?.id
        lyricTrack = track?.id
        lyricJob?.cancel()
        if (changed) lyrics = emptyList()
        lyricsError = null
        val name = track?.let { library.preferences.getString("lyric-source:${it.id}", null) }
        lyricSource = LyricSource.entries.firstOrNull { it.name == name } ?: LyricSource.Automatic
        val source = lyricSource
        loadingLyrics = track != null && (track.localUri == null || source != LyricSource.Automatic)
        if (track == null || !loadingLyrics) return
        lyricJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { LyricSources.load(track, source) }
                if (result.isNotEmpty()) lyrics = result
                else if (source != LyricSource.Automatic) lyricsError = "${source.label}没有匹配的同步歌词"
                else lyrics = emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                lyricsError = "歌词加载失败"
            } finally {
                if (isActive) loadingLyrics = false
            }
        }
    }

    internal fun changeAutoCheckUpdates(enabled: Boolean) {
        autoCheckUpdates = enabled
        library.preferences.edit().putBoolean("auto-check-updates", enabled).apply()
    }

    internal fun checkForUpdatesAtStartup() {
        if (checkedUpdatesAtStartup) return
        checkedUpdatesAtStartup = true
        if (autoCheckUpdates) checkForUpdates(automatic = true)
    }

    internal fun checkForUpdates(automatic: Boolean = false) {
        if (updateCheck == UpdateCheck.Checking) return
        updateCheck = UpdateCheck.Checking
        viewModelScope.launch {
            updateCheck = try {
                val release = withContext(Dispatchers.IO) {
                    val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
                    AndroidReleases.check(version)
                }
                if (automatic && autoCheckUpdates) startupUpdate = release
                if (release == null) UpdateCheck.UpToDate else UpdateCheck.Available(release)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (automatic) UpdateCheck.Idle else UpdateCheck.Failed
            }
        }
    }

    internal fun dismissStartupUpdate(release: AndroidRelease) {
        if (startupUpdate == release) startupUpdate = null
    }

    fun connectHandoff(uri: Uri?) {
        if (uri == null) return
        syncOperation {
            withContext(Dispatchers.IO) { handoff.connect(uri) }
            handoffConnected = handoff.connected
            readHandoffOffers()
        }
    }

    fun disconnectHandoff() {
        syncOperation {
            withContext(Dispatchers.IO) { handoff.disconnect() }
            handoffConnected = false
            handoffOffers = emptyList()
        }
    }

    fun refreshHandoff() {
        if (handoffConnected) syncOperation { readHandoffOffers() }
    }

    private suspend fun readHandoffOffers() {
        val uid = account?.id ?: return
        val offers = withContext(Dispatchers.IO) { handoff.offers(uid) }
        if (account?.id == uid) handoffOffers = offers
    }

    fun syncHandoffSettings() {
        val local = PortableSettings(audioQuality, showTranslation, alwaysHighestQuality)
        val qualityRevision = qualityPreferenceRevision
        val dirty = buildSet {
            if (library.preferences.getBoolean("sync-quality-dirty", false)) add(PortableSettingsCodec.QUALITY)
            if (library.preferences.getBoolean("sync-highest-quality-dirty", false) ||
                !library.preferences.contains("sync-highest-quality-dirty") && local.alwaysHighest) {
                add(PortableSettingsCodec.HIGHEST_QUALITY)
            }
            if (library.preferences.getBoolean("sync-translation-dirty", false)) add(PortableSettingsCodec.TRANSLATION)
        }
        syncOperation {
            val remote = withContext(Dispatchers.IO) { handoff.syncPreferences(local, dirty) }
            val preferences = library.preferences.edit()
            val applyQuality = qualityPreferenceRevision == qualityRevision
            val qualityChanged = applyQuality && (audioQuality != remote.quality || alwaysHighestQuality != remote.alwaysHighest)
            if (applyQuality) {
                audioQuality = remote.quality
                alwaysHighestQuality = remote.alwaysHighest
                if (qualityChanged) qualityPreferenceRevision++
                preferences.putString("audio-quality", remote.quality.wire).remove("sync-quality-dirty")
                    .putBoolean("always-highest-quality", remote.alwaysHighest).putBoolean("sync-highest-quality-dirty", false)
            }
            if (showTranslation == local.translation) {
                showTranslation = remote.translation
                preferences.putBoolean("lyrics-translation", remote.translation).remove("sync-translation-dirty")
            }
            preferences.apply()
            if (qualityChanged && !playbackQuality.switching && qualityCommand?.isDone != false) switchAudioResource()
            handoffStatus = "已同步播放音质和歌词翻译选项"
        }
    }

    fun publishHandoff() {
        if (playingPreview) return
        val uid = account?.id ?: return
        val player = controller ?: return
        val index = player.currentMediaItemIndex
        val tracks = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track() }
        val offset = player.currentPosition.coerceAtLeast(0L)
        val mode = when (player.repeatMode) {
            Player.REPEAT_MODE_ALL -> "all"
            Player.REPEAT_MODE_ONE -> "one"
            else -> "off"
        }
        syncOperation {
            withContext(Dispatchers.IO) { handoff.publish(uid, tracks, index, offset, mode) }
            handoffStatus = "已共享当前播放进度"
            readHandoffOffers()
        }
    }

    fun continueHandoff(offer: PlaybackOffer) {
        if (account?.id != offer.account) return
        val player = controller ?: return
        syncOperation {
            val incoming = withContext(Dispatchers.IO) { handoff.load(offer) }
            if (account?.id != offer.account || Netease.activeAccountID != offer.account) return@syncOperation
            player.setMediaItems(incoming.tracks.map(Track::mediaItem), incoming.currentIndex, offer.position)
            player.repeatMode = when (offer.repeat) {
                "all" -> Player.REPEAT_MODE_ALL
                "one" -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            // A shared shuffled queue already carries its order.
            player.shuffleModeEnabled = false
            player.prepare()
            player.play()
            handoffStatus = "正在接续 ${offer.track.title}"
        }
    }

    private fun syncOperation(operation: suspend () -> Unit) {
        if (handoffWorking) return
        handoffStatus = null
        handoffWorking = true
        handoffJob = viewModelScope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                handoffStatus = error.localizedMessage ?: "同步操作失败"
            } finally {
                if (isActive) handoffWorking = false
            }
        }
    }

    fun changeAlternateStreams(enabled: Boolean) {
        alternateStreams = enabled
        library.preferences.edit().putBoolean("alternate-streams", enabled).apply()
    }

    fun importCustomFile(uri: Uri?) {
        if (uri != null) importCustom { lx.importFile(uri) }
    }

    fun importCustomUrl(url: String) {
        importCustom { lx.importUrl(url) }
    }

    private fun importCustom(action: () -> Unit) {
        if (customWorking) return
        customWorking = true
        customError = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                customAvailable = lx.available()
                customEnabled = lx.enabled()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                customError = "音源导入失败，请检查文件或 HTTPS 链接"
            } finally {
                if (isActive) customWorking = false
            }
        }
    }

    fun changeCustomSource(enabled: Boolean) {
        if (!customAvailable || customWorking) return
        lx.setEnabled(enabled)
        customEnabled = enabled
    }

    fun removeCustomSource() {
        if (customWorking) return
        lx.remove()
        customAvailable = false
        customEnabled = false
        customError = null
    }

    fun changeAudioQuality(quality: AudioQuality) {
        if (playbackQuality.switching || qualityCommand?.isDone == false) return
        if (audioQuality == quality && !alwaysHighestQuality) return
        audioQuality = quality
        alwaysHighestQuality = false
        qualityPreferenceRevision++
        library.preferences.edit().putString("audio-quality", quality.wire).putBoolean("sync-quality-dirty", true)
            .putBoolean("always-highest-quality", false).putBoolean("sync-highest-quality-dirty", true).apply()
        switchAudioResource()
    }

    internal fun changeAlwaysHighestQuality() {
        if (playbackQuality.switching || qualityCommand?.isDone == false) return
        alwaysHighestQuality = !alwaysHighestQuality
        qualityPreferenceRevision++
        library.preferences.edit().putBoolean("always-highest-quality", alwaysHighestQuality)
            .putBoolean("sync-highest-quality-dirty", true).apply()
        switchAudioResource()
    }

    internal fun qualityOrigin(track: Track): PlaybackOrigin =
        playbackQuality.origin?.takeIf { playbackQuality.trackId == track.id }
            ?: PlaybackOrigin(track, local = track.localUri != null)

    private fun qualityQuery(track: Track): QualityQuery {
        val origin = qualityOrigin(track)
        return QualityQuery(track.id, origin, PlaybackStreams.accountScope(origin.track.playbackProvider), playbackOutput)
    }

    internal fun qualityOptionsFor(track: Track): List<DetectedQuality>? = qualityOptions.takeIf { qualityTrack == qualityQuery(track) }

    internal fun qualityFailedFor(track: Track): Boolean = qualityFailed && qualityTrack == qualityQuery(track)

    internal fun loadQualityOptions(track: Track, retry: Boolean = false) {
        val key = qualityQuery(track)
        if (!retry && qualityTrack == key) return
        qualityOptionsJob?.cancel()
        qualityTrack = key
        qualityFailed = false
        qualityOptions = null
        qualityOptionsJob = viewModelScope.launch {
            try {
                val options = runInterruptible(Dispatchers.IO) { PlaybackStreams.options(key.origin, lx, key.output) }
                if (current?.id == track.id && qualityTrack == key && qualityQuery(track) == key) qualityOptions = options
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current?.id == track.id && qualityTrack == key && qualityQuery(track) == key) {
                    qualityOptions = emptyList()
                    qualityFailed = true
                }
            }
        }
    }

    private fun switchAudioResource() {
        val player = controller ?: return
        val item = player.currentMediaItem ?: return
        val id = item.playbackResourceId() ?: return
        val revision = qualityPreferenceRevision
        val future = player.sendCustomCommand(SessionCommand(SWITCH_AUDIO_QUALITY, Bundle.EMPTY), Bundle().apply {
            putString("item", id)
            putString("quality", audioQuality.wire)
            putBoolean("highest", alwaysHighestQuality)
        })
        qualityCommand = future
        future.addListener({
            if (qualityCommand !== future || future.isCancelled) return@addListener
            if (current?.id == item.mediaId && revision != qualityPreferenceRevision) {
                switchAudioResource()
                return@addListener
            }
            if (current?.id == item.mediaId) qualityNotice = runCatching { future.get().extras.getString("notice") }.getOrNull()
        }, androidx.core.content.ContextCompat.getMainExecutor(app))
    }

    internal fun dismissQualityNotice() { qualityNotice = null }

    fun changeStayAwake(enabled: Boolean) {
        stayAwake = enabled
        library.preferences.edit().putBoolean("stay-awake", enabled).apply()
    }

    fun changeMixAudio(enabled: Boolean) {
        val player = controller ?: return
        player.sendCustomCommand(SessionCommand(MIX_AUDIO, Bundle.EMPTY), Bundle().apply { putBoolean("enabled", enabled) })
    }

    fun setSleepTimer(minutes: Int) {
        val player = controller ?: return
        player.sendCustomCommand(SessionCommand(SLEEP_TIMER, Bundle.EMPTY), Bundle().apply { putInt("minutes", minutes) })
    }

    fun clearHistory() {
        library.update(Library.HISTORY, emptyList())
    }

    override fun onCleared() {
        library.preferences.unregisterOnSharedPreferenceChangeListener(libraryObserver)
        MediaController.releaseFuture(controllerFuture)
    }
}
