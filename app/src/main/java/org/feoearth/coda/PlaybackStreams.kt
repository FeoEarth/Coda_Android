package org.feoearth.coda

import java.io.IOException

internal data class PlaybackAccount(val id: String?, val credentialFingerprint: String) {
    // QQPlayback retries a verified renewal itself. The same account can return the renewed revision.
    fun acceptsResolution(provider: MusicProvider?, current: PlaybackAccount) =
        this == current || provider == MusicProvider.QQ && id != null && id == current.id
}

internal object PlaybackStreams {
    fun accountScope(provider: MusicProvider?): String? = accountRevision(provider).id

    fun accountRevision(provider: MusicProvider?): PlaybackAccount {
        val credentials = when (provider) {
            MusicProvider.Netease -> Netease.session
            MusicProvider.QQ -> QQMusic.credentials
            MusicProvider.Kugou -> Kugou.credentials
            MusicProvider.Bodian -> Bodian.credentials
            MusicProvider.Qishui -> Qishui.credentials
            null -> emptyMap()
        }
        val (id, token) = when (provider) {
            MusicProvider.Netease -> Netease.activeAccountID?.toString() to credentials["MUSIC_U"]
            MusicProvider.QQ -> QQCredential.parse(credentials)?.let { it.id to it.key } ?: (null to null)
            MusicProvider.Kugou, MusicProvider.Bodian -> credentials["userid"] to credentials["token"]
            MusicProvider.Qishui -> qishuiSessionIdentity(credentials)
            null -> null to null
        }
        val fingerprint = token?.let { value ->
            java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
        }.orEmpty()
        return PlaybackAccount(id, fingerprint)
    }

    fun resolve(
        origin: PlaybackOrigin, quality: AudioQuality, highest: Boolean, lx: LxSource, qishuiCache: QishuiAudioCache,
        output: AudioOutputCapabilities = PlaybackOutput.current, rejected: RejectedAudio = RejectedAudio(),
    ): ResolvedPlayback {
        val started = System.nanoTime()
        val track = origin.track
        val id = track.id.substringAfter(':', track.id)
        if (origin.attempt == PlaybackAttempt.Custom) {
            val script = origin.scriptId ?: throw TrackUnavailable()
            val order = AudioQualityPolicy.order(null, quality, highest)
            val choices = AudioCandidates(order, rejected)
            for (tier in order) {
                if ("lx/$script/${tier.wire}" in rejected.variants) continue
                choices.offer(choices.tryResource {
                    lx.audioResource(script, track, tier, exact = true)?.copy(tierCode = "lx/$script/${tier.wire}")
                }, fallback = tier == AudioQuality.Standard)
                if (choices.canStop(tier)) break
            }
            val audio = choices.result()
            return ResolvedPlayback(origin, audio.copy(responseMs = (System.nanoTime() - started) / 1_000_000), accepted = order)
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
                QishuiPlayback.resolve(id, quality, highest, qishuiCache, rejected, track.duration) to "https://qishui.douyin.com/"
            null -> throw TrackUnavailable()
        }
        val accepted = AudioQualityPolicy.order(track.playbackProvider, quality, highest).takeUnless { audio.preview }
        return ResolvedPlayback(origin, audio.copy(responseMs = audio.responseMs ?: (System.nanoTime() - started) / 1_000_000), referer, accepted = accepted)
    }

    fun options(origin: PlaybackOrigin, lx: LxSource, qishuiCache: QishuiAudioCache, output: AudioOutputCapabilities): List<DetectedQuality> {
        if (origin.local) return emptyList()
        val track = origin.track
        val id = track.id.substringAfter(':', track.id)
        if (origin.attempt == PlaybackAttempt.Custom) {
            val script = origin.scriptId ?: return emptyList()
            return probeOptions(AudioQualityPolicy.basic) { lx.audioResource(script, track, it, exact = true) }
        }
        return when (track.playbackProvider) {
            MusicProvider.Netease -> Netease.qualityOptions(id.toLong(), output, track.duration)
            MusicProvider.QQ -> QQPlayback.options(track)
            MusicProvider.Qishui -> QishuiPlayback.options(id, track.duration, qishuiCache)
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
