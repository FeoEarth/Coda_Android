package org.feoearth.coda

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal object PlaybackDuration {
    fun matches(expected: Long, actual: Long): Boolean =
        expected > 0 && actual > 0 && abs(expected - actual) <= minOf(maxOf(2_000, expected / 33), maxOf(125, expected / 15), 5_000)
}

internal class PlaybackResolutionFailure(val failures: Map<String, String>) :
    IOException(failures.entries.joinToString("\n") { "${it.key}：${it.value}" }.ifBlank { "没有可播放的完整音频" })

internal data class RankedAudio<I, T>(val choice: Pair<I, T>?, val failures: Map<I, String>)

/**
 * Favor priority when it is ready in time. The caller can proceed without
 * waiting for a losing socket to finish unwinding its own bounded timeout.
 */
internal suspend fun <I, T : Any> racePlayback(
    options: List<I>, windowMs: Long, deadlineMs: Long,
    reason: (Exception) -> String = { it.localizedMessage ?: "无法播放" },
    fetch: suspend (I) -> T,
): RankedAudio<I, T> {
    if (options.isEmpty()) return RankedAudio(null, emptyMap())
    data class Result<T>(val rank: Int, val value: T?, val error: String?)
    val parent = currentCoroutineContext()
    val children = CoroutineScope(parent.minusKey(Job) + SupervisorJob())
    val events = Channel<Result<T>>(options.size)
    val failures = linkedMapOf<I, String>()
    val results = mutableMapOf<Int, T>()
    val pending = options.indices.toMutableSet()
    val start = System.nanoTime()
    val grace = start + TimeUnit.MILLISECONDS.toNanos(windowMs)
    val deadline = start + TimeUnit.MILLISECONDS.toNanos(deadlineMs)
    try {
        for ((rank, option) in options.withIndex()) children.launch {
            val result: Result<T> = try {
                Result(rank, fetch(option), null)
            } catch (cancelled: CancellationException) {
                if (events.trySend(Result(rank, null, "请求已取消")).isSuccess) throw cancelled
                return@launch
            } catch (error: Exception) {
                Result<T>(rank, null, reason(error))
            }
            events.trySend(result)
        }
        while (pending.isNotEmpty()) {
            val now = System.nanoTime()
            val rank = results.keys.minOrNull()
            if (rank != null && (now >= grace || pending.none { it < rank })) break
            if (now >= deadline) break
            val wake = if (now < grace && rank != null) minOf(grace, deadline) else deadline
            val next = kotlinx.coroutines.withTimeoutOrNull(TimeUnit.NANOSECONDS.toMillis(wake - now).coerceAtLeast(1)) {
                events.receive()
            } ?: continue
            pending.remove(next.rank)
            if (next.value != null) results[next.rank] = next.value
            else failures[options[next.rank]] = requireNotNull(next.error)
        }
        val winner = results.keys.minOrNull()?.let { options[it] to results.getValue(it) }
        if (winner == null) pending.forEach { failures[options[it]] = "查找超时" }
        return RankedAudio(winner, failures)
    } finally {
        events.close()
        children.cancel()
    }
}

internal enum class PlaybackIntent { Normal, Aggregate, Version }

internal sealed interface PlaybackSelection {
    data class Platform(val provider: MusicProvider, val quality: AudioQuality? = null) : PlaybackSelection
    data class Script(val id: String) : PlaybackSelection
}

internal class PlaybackRouting(
    private val platformOrder: () -> List<MusicProvider>,
    private val usable: (MusicProvider) -> Boolean,
    private val preferred: (MusicProvider) -> Boolean = { true },
    private val versions: PlaybackVersionIndex = playbackVersions,
    private val lookup: suspend (MusicProvider, String) -> List<Track> = { provider, query ->
        fetchSearchPage(provider, query, CatalogKind.Songs, null).tracks
    },
    private val stream: (PlaybackOrigin, PlaybackPreference, RejectedAudio) -> ResolvedPlayback,
) {
    private val io = Dispatchers.IO.limitedParallelism(8)

    suspend fun version(track: Track, provider: MusicProvider): Track {
        if (track.playbackProvider == provider) return track
        if (!track.canMatchPlaybackSource() || !usable(provider)) throw TrackUnavailable()
        versions.version(track, provider)?.let { return it }
        for (query in PlaybackIdentity.queries(track)) {
            val candidates = lookup(provider, query)
            val match = candidates.firstOrNull { PlaybackIdentity.matches(track, it) }
            if (match != null) {
                versions.remember(track, listOf(match))
                versions.remember(match, listOf(track))
                return match
            }
        }
        throw TrackUnavailable("没有找到同一录音")
    }

    suspend fun official(original: Track, provider: MusicProvider, preference: PlaybackPreference,
        rejected: RejectedAudio = RejectedAudio()): ResolvedPlayback {
        if (!usable(provider)) throw TrackUnavailable("该平台已停用")
        val matched = version(original, provider)
        val attempt = if (original.playbackProvider == provider) PlaybackAttempt.Official else PlaybackAttempt.forProvider(provider)
        val revision = PlaybackStreams.accountRevision(provider)
        if (original.privateCloud && (original.cloudAccount == null || original.cloudAccount != revision.id)) {
            throw TrackUnavailable("请切回此云盘文件所属账号")
        }
        val resource = runInterruptible(io) { stream(PlaybackOrigin(matched, attempt), preference, rejected) }
        val effective = PlaybackStreams.accountRevision(provider)
        if (!revision.acceptsResolution(provider, effective)) throw TrackUnavailable("播放账号已切换")
        if (!resource.audio.isFullFor(matched, requireProof = attempt.provider != null)) throw TrackUnavailable()
        return resource.copy(account = effective.id, accountRevision = effective, preference = preference)
    }

    suspend fun resolve(original: Track, preference: PlaybackPreference, alternates: Boolean,
        aggregatePlayback: Boolean = false, retry: PlaybackOrigin? = null, rejected: Map<PlaybackOrigin, RejectedAudio> = emptyMap(),
        exhausted: Set<PlaybackOrigin> = emptySet()): ResolvedPlayback {
        val originalPlatform = original.playbackProvider ?: throw TrackUnavailable()
        val failures = linkedMapOf<String, String>()
        val target = retry?.track?.playbackProvider ?: originalPlatform
        val aggregate = aggregatePlayback && versions.aggregateTracks(original).isNotEmpty()
        val candidates = platformOrder().filter { provider ->
            usable(provider) && exhausted.none { it.track.playbackProvider == provider && it.scriptId == null }
        }
        val canAlternate = alternates && original.canMatchPlaybackSource() &&
            (originalPlatform != MusicProvider.Qishui || aggregate)
        val higher = if (canAlternate && retry == null) candidates
            .takeWhile { it != originalPlatform }.filter { preferred(it) || aggregate && versions.version(original, it) != null }
            else emptyList()
        val firstGroup = higher + listOf(target).filter { provider ->
            retry?.scriptId == null && usable(provider) &&
                exhausted.none { it.track.playbackProvider == provider && it.scriptId == null }
        }
        suspend fun play(provider: MusicProvider): ResolvedPlayback {
            val old = rejected.keys.firstOrNull { it.track.playbackProvider == provider && it.scriptId == null }
            return official(original, provider, preference, old?.let(rejected::get) ?: RejectedAudio())
        }
        suspend fun select(providers: List<MusicProvider>): ResolvedPlayback? {
            val result = racePlayback(providers, 2_500, 22_000, ::playbackFailureMessage, ::play)
            failures.putAll(result.failures.mapKeys { it.key.label })
            return result.choice?.second?.copy(previousFailures = failures.toMap())
        }
        select(firstGroup)?.let { return it }
        if (!usable(target)) failures[target.label] = "该平台已停用"
        if (canAlternate) select(candidates.filter { it !in firstGroup })?.let { return it }
        throw PlaybackResolutionFailure(failures)
    }

    suspend fun custom(original: Track, grant: ResolvedPlayback, script: String, preference: PlaybackPreference): ResolvedPlayback {
        val provider = grant.origin.track.playbackProvider ?: throw TrackUnavailable()
        val revision = grant.accountRevision ?: throw TrackUnavailable()
        // Custom audio can only supplement an official full-play grant for the same recording.
        if (original.privateCloud || original.localUri != null || grant.origin.scriptId != null ||
            !grant.audio.isFullFor(grant.origin.track, requireProof = true) ||
            (original.id != grant.origin.track.id && !PlaybackIdentity.matches(original, grant.origin.track)) ||
            !usable(provider)) throw TrackUnavailable("当前歌曲缺少可核验的官方完整播放授权")
        val resource = runInterruptible(io) {
            checkAccount(provider, revision)
            stream(grant.origin.copy(attempt = PlaybackAttempt.Custom, scriptId = script), preference, RejectedAudio())
        }
        checkAccount(provider, revision)
        if (!resource.audio.isFullFor(grant.origin.track, requireProof = true)) throw TrackUnavailable()
        return resource.copy(account = revision.id, accountRevision = revision, preference = preference)
    }

    private fun checkAccount(provider: MusicProvider, expected: PlaybackAccount) {
        if (expected != PlaybackStreams.accountRevision(provider)) throw TrackUnavailable("播放账号已切换")
    }
}

internal fun OfficialAudio.isFullFor(track: Track, requireProof: Boolean): Boolean =
    !preview && (durationMs == null || track.duration <= 0 || PlaybackDuration.matches(track.duration, durationMs)) &&
        (!requireProof || verified)

internal fun playbackFailureMessage(error: Exception): String = when (error) {
    is SignerConsentRequired, is SignerConfigurationChanged, is SignerServiceFailure, is QishuiSessionExpired, is CustomSourceApprovalRequired, is TrackUnavailable,
    is PlaybackResolutionFailure -> error.localizedMessage ?: "无法播放"
    is java.net.SocketTimeoutException -> "连接超时"
    is java.net.UnknownHostException -> "域名解析失败"
    else -> "音频请求失败"
}
