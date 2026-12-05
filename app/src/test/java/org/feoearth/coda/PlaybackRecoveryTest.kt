package org.feoearth.coda

import java.net.URI
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class PlaybackRecoveryTest {
    private val netease = Track("123", "晴天", "周杰倫", "葉惠美", duration = 240_000)
    private val qq = netease.copy(id = "qq:123", title = "晴天 (专辑版)", artist = "周杰伦", album = "叶惠美")
    private val soda = qq.copy(id = "qishui:123")
    private val settings = PlaybackPreference(AudioQuality.Standard, highest = false)

    private fun audio(origin: PlaybackOrigin, preview: Boolean = false, duration: Long? = 240_000) =
        ResolvedPlayback(origin, OfficialAudio(URI("https://cdn.example.com/sound.mp3"), AudioQuality.Standard,
            preview = preview, durationMs = duration, tierCode = "basic", fileId = "one"),
            accountRevision = PlaybackAccount(null, ""))

    @Test fun rankedPlaybackWaitsForAPlayableHigherPriority() = runBlocking {
        val order = listOf(MusicProvider.QQ, MusicProvider.Netease, MusicProvider.Kugou)
        val result = racePlayback(order, 1_000, 2_000) {
            when (it) {
                MusicProvider.QQ -> { delay(40); "preferred" }
                MusicProvider.Netease -> "ready"
                else -> awaitCancellation()
            }
        }
        assertEquals(MusicProvider.QQ to "preferred", result.choice)
    }

    @Test fun graceDoesNotWaitForALosingTransportToUnwind() = runBlocking {
        val release = CompletableDeferred<Unit>()
        try {
            val result = withTimeout(1_000) { racePlayback(listOf(1, 2), 40, 3_000) { rank ->
                if (rank == 1) withContext(NonCancellable) { release.await() }
                rank
            } }
            assertEquals(2 to 2, result.choice)
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun aggregateVersionsReachPlaybackAndPreviewIsRejected() = runBlocking {
        val index = PlaybackVersionIndex()
        index.remember(netease, listOf(qq), aggregate = true)
        val routing = PlaybackRouting({ listOf(MusicProvider.Netease, MusicProvider.QQ) }, { true }, versions = index,
            lookup = { _, _ -> error("known version must travel from search") }) { origin, _, _ ->
            audio(origin, preview = origin.track.playbackProvider == MusicProvider.Netease)
        }
        val result = routing.resolve(netease, settings, alternates = true, aggregatePlayback = true)
        assertEquals(qq.id, result.origin.track.id)
        assertEquals(PlaybackAttempt.QQ, result.origin.attempt)
        assertTrue(result.previousFailures.containsKey(MusicProvider.Netease.label))
        assertFalse(result.audio.preview)
    }

    @Test fun sodaStandaloneFailureIsVisibleEvenAfterAnAggregateLookup() = runBlocking {
        val index = PlaybackVersionIndex()
        index.remember(soda, listOf(qq), aggregate = true)
        val routing = PlaybackRouting({ listOf(MusicProvider.Qishui, MusicProvider.QQ) }, { true }, versions = index) { origin, _, _ ->
            if (origin.track == soda) throw SignerConsentRequired(SignerPurpose.Account)
            audio(origin)
        }
        val failure = runCatching { routing.resolve(soda, settings, alternates = true) }.exceptionOrNull()
        assertTrue(failure is PlaybackResolutionFailure)
        assertTrue(failure?.message?.contains("第三方服务") == true)
        val result = routing.resolve(soda, settings, alternates = true, aggregatePlayback = true)
        assertEquals(qq.id, result.origin.track.id)
        assertTrue(result.previousFailures.containsKey(MusicProvider.Qishui.label))
    }

    @Test fun retryTargetsTheActualProviderAndDoesNotRetryExhaustedResources() = runBlocking {
        val index = PlaybackVersionIndex()
        index.remember(netease, listOf(qq))
        val routing = PlaybackRouting({ listOf(MusicProvider.Netease, MusicProvider.QQ) }, { true }, versions = index) { origin, _, rejected ->
            assertEquals(qq, origin.track)
            assertEquals(setOf("lower"), rejected.variants)
            audio(origin)
        }
        val qqOrigin = PlaybackOrigin(qq, PlaybackAttempt.QQ)
        val result = routing.resolve(netease, settings, alternates = true, retry = qqOrigin,
            rejected = mapOf(qqOrigin to RejectedAudio(variants = setOf("lower"))), exhausted = setOf(PlaybackOrigin(netease)))
        assertEquals(qqOrigin, result.origin)
    }

    @Test fun officialQqRenewalMayKeepItsAccountAndCannotSwitchToADifferentAccount() {
        val original = PlaybackAccount("account", "old")
        assertTrue(original.acceptsResolution(MusicProvider.QQ, PlaybackAccount("account", "renewed")))
        assertFalse(original.acceptsResolution(MusicProvider.QQ, PlaybackAccount("another", "renewed")))
        assertFalse(original.acceptsResolution(MusicProvider.Qishui, PlaybackAccount("account", "renewed")))
    }

    @Test fun equalVerifiedQualityFavorsOfficialAndFailedOptionsCannotWin() {
        fun option(name: String, selection: PlaybackSelection, quality: AudioQuality, error: String? = null) =
            PlaybackSourceOption(name, selection, PlaybackResourceFacts(MusicProvider.QQ, null, DetectedQuality(quality),
                "audio/flac", 10_000L, 120L), error)
        val official = option("official", PlaybackSelection.Platform(MusicProvider.QQ, AudioQuality.Lossless), AudioQuality.Lossless)
        val same = option("script", PlaybackSelection.Script("a"), AudioQuality.Lossless)
        val better = option("script 2", PlaybackSelection.Script("b"), AudioQuality.HiRes)
        assertEquals(official, bestPlaybackSource(listOf(same, official, better.copy(error = "unavailable"))))
        assertEquals(better, bestPlaybackSource(listOf(official, better)))
    }

    @Test fun rejectsPrivateCloudCrossPlatformAndCustomPlaybackWithoutAFullGrant() = runBlocking {
        val index = PlaybackVersionIndex()
        val cloud = netease.copy(privateCloud = true, cloudAccount = "owner")
        index.remember(cloud, listOf(qq), aggregate = true)
        assertNull(index.version(cloud, MusicProvider.QQ))
        val routing = PlaybackRouting({ MusicProvider.entries }, { true }, versions = index) { _, _, _ ->
            error("refused releases must not reach a transport")
        }
        val origin = PlaybackOrigin(netease)
        assertTrue(runCatching { routing.custom(netease, audio(origin, preview = true), "script", settings) }
            .exceptionOrNull() is TrackUnavailable)
        assertTrue(runCatching { routing.custom(netease, audio(origin, duration = 45_000), "script", settings) }
            .exceptionOrNull() is TrackUnavailable)
        assertTrue(runCatching { routing.official(cloud, MusicProvider.Netease, settings) }
            .exceptionOrNull() is TrackUnavailable)
        assertFalse(PlaybackIdentity.matches(netease, qq.copy(title = "晴天 (Live)")))
        assertFalse(PlaybackDuration.matches(900, 25))
    }
}
