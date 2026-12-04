package org.feoearth.coda

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AudioOutputCapabilities(val channels: Int = 2) {
    val spatialTypes: List<String> get() =
        (if (channels >= 6) listOf("c512", "c51") else emptyList()) + listOf("ste2", "ste", "aac2", "aac")
}

internal object PlaybackOutput {
    private val state = MutableStateFlow(AudioOutputCapabilities())
    val updates = state.asStateFlow()
    val current get() = state.value

    fun update(device: AudioDeviceInfo?) {
        val channels = (device?.channelCounts?.maxOrNull() ?: 0)
        val masks = device?.channelMasks?.maxOfOrNull(Integer::bitCount) ?: 0
        val indices = device?.channelIndexMasks?.maxOfOrNull(Integer::bitCount) ?: 0
        state.value = AudioOutputCapabilities(maxOf(channels, masks, indices).takeIf { it > 0 } ?: 2)
    }
}

/** Tracks the device used by the media AudioTrack, including on Android versions
 * whose public prospective-route query is unavailable. */
internal class PlaybackRouteMonitor(context: Context, private val handler: Handler) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private var track: AudioTrack? = null
    @Volatile private var closed = false
    private val listener = AudioRouting.OnRoutingChangedListener { router ->
        if (router == track) refresh()
    }
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    init {
        manager?.registerAudioDeviceCallback(devices, handler)
        refresh()
    }

    fun observe(audioTrack: AudioTrack) {
        handler.post {
            if (closed || track == audioTrack) return@post
            track?.removeOnRoutingChangedListener(listener)
            track = audioTrack
            audioTrack.addOnRoutingChangedListener(listener, handler)
            refresh()
        }
    }

    private fun refresh() {
        if (closed) return
        val routed = runCatching { track?.routedDevice }.getOrNull()
        val prospective = if (Build.VERSION.SDK_INT >= 33) {
            runCatching { manager?.getAudioDevicesForAttributes(attributes)?.firstOrNull() }.getOrNull()
        } else null
        PlaybackOutput.update(routed ?: prospective)
    }

    fun close() {
        closed = true
        manager?.unregisterAudioDeviceCallback(devices)
        track?.removeOnRoutingChangedListener(listener)
        track = null
        PlaybackOutput.update(null)
    }
}

@OptIn(UnstableApi::class)
internal fun AudioSpecification.hasDecoder(): Boolean {
    if (mime == "audio/raw") return sampleRate > 0 && channels > 0
    val format = Format.Builder().setSampleMimeType(mime)
        .setSampleRate(sampleRate.takeIf { it > 0 } ?: Format.NO_VALUE)
        .setChannelCount(channels.takeIf { it > 0 } ?: Format.NO_VALUE)
        .setCodecs(codecs).build()
    return runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false).any { it.isFormatSupported(format) } }
        .getOrDefault(false)
}
