package org.feoearth.coda

import java.io.IOException

internal object PlaybackStreams {
    fun accountScope(provider: MusicProvider?): String? = when (provider) {
        MusicProvider.Netease -> Netease.activeAccountID?.toString()
        MusicProvider.QQ -> QQCredential.parse(QQMusic.credentials)?.id
        MusicProvider.Kugou -> Kugou.credentials["userid"]
        MusicProvider.Bodian -> Bodian.credentials["userid"]
        MusicProvider.Qishui -> Qishui.credentials["userid"]
        null -> null
    }

    fun resolve(
        origin: PlaybackOrigin, quality: AudioQuality, highest: Boolean, lx: LxSource, qishuiCache: QishuiAudioCache,
        output: AudioOutputCapabilities = PlaybackOutput.current, rejected: RejectedAudio = RejectedAudio(),
    ): ResolvedPlayback {
        val track = origin.track
        val id = track.id.substringAfter(':', track.id)
        if (origin.attempt == PlaybackAttempt.Custom) {
            val order = AudioQualityPolicy.order(null, quality, highest)
            val choices = AudioCandidates(order, rejected)
            for (tier in order) {
                if ("lx/${tier.wire}" in rejected.variants) continue
                choices.offer(choices.tryResource {
                    lx.audioResource(track, tier, exact = true)?.copy(tierCode = "lx/${tier.wire}")
                }, fallback = tier == AudioQuality.Standard)
                if (choices.canStop(tier)) break
            }
            return ResolvedPlayback(origin, choices.result(), accepted = order)
        }
        val (audio, referer) = when (track.playbackProvider) {
            MusicProvider.Netease -> {
                val numeric = id.toLongOrNull() ?: throw TrackUnavailable()
                val trial = origin.attempt == PlaybackAttempt.Preview
                val audio = if (trial) Netease.previewResource(numeric) else {
                    Netease.audioResource(numeric, quality, highest, output = output, rejected = rejected, duration = track.duration)
                }
                audio to "https://music.163.com/"
            }
            MusicProvider.QQ ->
                QQPlayback.resolve(id, track.mediaMid, quality, highest, rejected) to "https://y.qq.com/"
            MusicProvider.Kugou ->
                Kugou.audioResource(track, quality, highest, rejected) to "https://www.kugou.com/"
            MusicProvider.Bodian ->
                Bodian.audioResource(id, track.providerToken, quality, track.duration, highest, rejected) to "https://bodian-oia.kuwo.cn/"
            MusicProvider.Qishui ->
                Qishui.audioResource(id, quality, qishuiCache::prepare, highest, rejected, track.duration) to "https://qishui.douyin.com/"
            null -> throw TrackUnavailable()
        }
        val accepted = AudioQualityPolicy.order(track.playbackProvider, quality, highest).takeUnless { audio.preview }
        return ResolvedPlayback(origin, audio, referer, accepted = accepted)
    }

    fun options(origin: PlaybackOrigin, lx: LxSource, output: AudioOutputCapabilities): List<DetectedQuality> {
        if (origin.local) return emptyList()
        val track = origin.track
        val id = track.id.substringAfter(':', track.id)
        if (origin.attempt == PlaybackAttempt.Custom) {
            return probeOptions(AudioQualityPolicy.basic) { lx.audioResource(track, it, exact = true) }
        }
        return when (track.playbackProvider) {
            MusicProvider.Netease -> Netease.qualityOptions(id.toLong(), output, track.duration)
            MusicProvider.QQ -> QQPlayback.options(track)
            MusicProvider.Qishui -> Qishui.qualityOptions(id, track.duration)
            MusicProvider.Kugou -> Kugou.qualityOptions(track)
            MusicProvider.Bodian -> Bodian.qualityOptions(id, track.providerToken, track.duration)
            null -> emptyList()
        }
    }

    private fun probeOptions(tiers: List<AudioQuality>, resolve: (AudioQuality) -> OfficialAudio?): List<DetectedQuality> {
        var failure: Exception? = null
        var answered = false
        val result = tiers.mapNotNull { tier ->
            if (Thread.currentThread().isInterrupted) throw IOException("音质查询已取消")
            try {
                val audio = resolve(tier)
                answered = true
                audio
            } catch (_: TrackUnavailable) {
                answered = true
                null
            } catch (error: Exception) {
                failure = error
                null
            }
        }.qualityOptions()
        if (!answered) failure?.let { throw it }
        return result
    }
}
