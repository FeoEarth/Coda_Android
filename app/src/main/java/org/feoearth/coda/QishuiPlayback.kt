// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import java.io.IOException

internal object QishuiPlayback {
    private const val referer = "https://qishui.douyin.com/"

    fun resolve(
        id: String, requested: AudioQuality, highest: Boolean, cache: QishuiAudioCache,
        rejected: RejectedAudio, duration: Long,
    ): OfficialAudio {
        val order = AudioQualityPolicy.order(MusicProvider.Qishui, requested, highest)
        val choices = AudioCandidates(order, rejected)
        val completed = visit(id, duration, order, cache) { resource, inspect ->
            val variant = "qishui/${resource.url.rawPath}"
            if (variant !in rejected.variants) choices.offer(choices.tryResource(inspect),
                fallback = resource.playAuth == null && resource.quality in setOf(null, AudioQuality.Standard))
            choices.canStop(order.first())
        }
        return try {
            choices.result()
        } catch (error: TrackUnavailable) {
            throw completed ?: error
        }
    }

    fun options(id: String, duration: Long, cache: QishuiAudioCache): List<DetectedQuality> {
        val options = mutableListOf<OfficialAudio>()
        val failure = visit(id, duration, AudioQualityPolicy.order(MusicProvider.Qishui, AudioQuality.Standard, true), cache) { _, inspect ->
            try {
                inspect()?.let(options::add)
            } catch (_: IOException) {
                checkAudioRequest()
            }
            options.size >= 8
        }
        if (options.isEmpty() && failure != null) throw failure
        return options.qualityOptions()
    }

    private fun visit(
        id: String, expected: Long, order: List<AudioQuality>, cache: QishuiAudioCache,
        onResource: (QishuiStream, () -> OfficialAudio?) -> Boolean,
    ): IOException? {
        require(id.matches(Regex("[0-9]{1,20}")))
        val session = Qishui.credentials
        val loggedIn = session["userid"] != null && Qishui.validToken(session["sessionid"])
        val seen = mutableSetOf<String>()
        var failure: IOException? = null
        var protectedChecks = 0
        fun checkSession() {
            checkAudioRequest()
            if (!Qishui.hasSameSession(session)) throw SignerConfigurationChanged()
        }
        val requests = if (loggedIn) listOf(true, false, false) else listOf(false, false)
        for ((index, signed) in requests.withIndex()) {
            checkSession()
            val started = System.nanoTime()
            val streams = try {
                val body = if (signed) Qishui.playbackTrackInfo(id, session)
                    else Qishui.trackInfo(id, fromPC = index == if (loggedIn) 1 else 0, session = emptyMap())
                Qishui.playbackResources(id, body, expected, signed)
            } catch (error: IOException) {
                checkSession()
                if (failure == null || signed) failure = error
                continue
            }
            val sorted = streams.sortedWith(compareBy<QishuiStream> {
                order.indexOf(it.quality).let { rank -> if (rank >= 0) rank else order.size }
            }.thenBy { it.playAuth != null }.thenByDescending { it.bitrate })
            for (resource in sorted) {
                if (seen.size >= 12 || !seen.add(resource.url.toString())) continue
                checkSession()
                val done = onResource(resource) {
                    val variant = "qishui/${resource.url.rawPath}"
                    val inspected = if (resource.playAuth == null) {
                        OfficialAudioProbe.remote(resource.url, referer, resource.durationMs)
                    } else {
                        if (protectedChecks++ >= 4) null
                        else OfficialAudioProbe.local(cache.prepare(resource, session), resource.durationMs)
                            ?.takeIf { it.durationMs != null }
                    }
                    checkSession()
                    inspected?.takeIf { it.verified && it.specification?.hasDecoder() != false }?.copy(
                        fileId = resource.url.rawPath, tierCode = variant,
                        durationMs = inspected.durationMs ?: resource.durationMs,
                        responseMs = (System.nanoTime() - started) / 1_000_000,
                    )
                }
                if (done) return null
            }
        }
        return failure
    }
}
