// SPDX-License-Identifier: AGPL-3.0-or-later
// Audio tier identifiers follow Coda's unified audio-quality settings.
package org.feoearth.coda

import java.io.IOException
import java.io.InterruptedIOException

enum class AudioQuality(val wire: String, val label: String) {
    Standard("standard", "标准"),
    Higher("higher", "高品质"),
    Extra("exhigh", "高品质"),
    Lossless("lossless", "无损"),
    HiRes("hires", "高解析度无损"),
    Effect("jyeffect", "高清臻音"),
    Spatial("sky", "沉浸环绕声"),
    Master("jymaster", "超清母带");

    companion object {
        internal fun parse(value: String?) = entries.firstOrNull { it.wire == value }
        fun fromWire(value: String?) = parse(value) ?: Standard
    }
}

internal val AudioQuality.preferenceGroup get() = if (this == AudioQuality.Higher) AudioQuality.Extra else this
internal val AudioQuality.isSpecial get() = when (this) {
    AudioQuality.Master, AudioQuality.Spatial, AudioQuality.Effect -> true
    else -> false
}

internal object AudioQualityPolicy {
    val basic = listOf(AudioQuality.HiRes, AudioQuality.Lossless, AudioQuality.Extra, AudioQuality.Higher, AudioQuality.Standard)
    val highest = listOf(AudioQuality.Master, AudioQuality.Spatial, AudioQuality.Effect) + basic
    val settings = highest.asReversed().filterNot { it == AudioQuality.Higher }

    fun order(provider: MusicProvider?, quality: AudioQuality, alwaysHighest: Boolean): List<AudioQuality> {
        val order = when {
            alwaysHighest -> highest
            quality.isSpecial -> listOf(quality) + basic
            else -> basic.dropWhile { it != quality.preferenceGroup }
        }
        return if (provider == MusicProvider.Netease) order else order.filterNot(AudioQuality::isSpecial)
    }
}

internal data class RejectedAudio(
    val variants: Set<String> = emptySet(),
    val files: Set<String> = emptySet(),
) {
    fun without(audio: OfficialAudio): RejectedAudio =
        RejectedAudio(variants + listOfNotNull(audio.tierCode), files + audio.identity)

    fun accepts(audio: OfficialAudio): Boolean = audio.tierCode !in variants && audio.identity !in files

    private val OfficialAudio.identity get() = fileId ?: url.rawPath.orEmpty().ifBlank { url.toASCIIString() }
}

internal fun checkAudioRequest() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("音质请求已取消")
}

internal class AudioCandidates(val order: List<AudioQuality>, private val rejected: RejectedAudio) {
    private var rank = Int.MAX_VALUE
    private var best: OfficialAudio? = null
    private var lastError: IOException? = null

    fun offer(audio: OfficialAudio?, fallback: Boolean = false) {
        if (audio == null || !rejected.accepts(audio) || audio.specification?.hasDecoder() == false) return
        val actual = audio.quality
        val index = if (actual == null && fallback) order.size else order.indexOf(actual)
        if (index in 0 until rank) {
            rank = index
            best = audio
        }
    }

    fun tryResource(fetch: () -> OfficialAudio?): OfficialAudio? {
        checkAudioRequest()
        return try {
            fetch()
        } catch (error: IOException) {
            checkAudioRequest()
            if (error !is TrackUnavailable || lastError == null) lastError = error
            null
        }
    }

    fun canStop(requested: AudioQuality): Boolean = rank <= order.indexOf(requested)
    fun result(): OfficialAudio = best ?: throw (lastError ?: TrackUnavailable())
}

internal fun Iterable<OfficialAudio>.qualityOptions(): List<DetectedQuality> = asSequence()
    .filter { it.verified && !it.preview && it.specification?.hasDecoder() != false }
    .mapNotNull { audio -> audio.quality?.let { DetectedQuality(it, audio.bitrate, audio.estimatedBitrate) } }
    .sortedWith(compareByDescending<DetectedQuality> { AudioQualityPolicy.highest.indexOf(it.quality) }
        .thenByDescending { it.bitrate ?: 0 })
    .distinctBy(DetectedQuality::quality).toList()

// Some providers have playback but do not implement the editable cloud library.
internal val Track.playbackProvider: MusicProvider?
    get() = if (localUri != null) null else when {
        id.startsWith("qq:") -> MusicProvider.QQ
        id.startsWith("kugou:") -> MusicProvider.Kugou
        id.startsWith("qishui:") -> MusicProvider.Qishui
        id.startsWith("bodian:") -> MusicProvider.Bodian
        else -> id.toLongOrNull()?.takeIf { it > 0 }?.let { MusicProvider.Netease }
    }
