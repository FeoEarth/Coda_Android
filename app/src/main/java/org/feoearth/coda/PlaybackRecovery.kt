package org.feoearth.coda

internal enum class PlaybackAttempt(val provider: MusicProvider? = null) {
    Official,
    Refresh,
    Custom,
    Netease(MusicProvider.Netease),
    QQ(MusicProvider.QQ),
    Kugou(MusicProvider.Kugou),
    Bodian(MusicProvider.Bodian),
    Qishui(MusicProvider.Qishui),
    Preview;

    companion object {
        fun forProvider(provider: MusicProvider): PlaybackAttempt = entries.first { it.provider == provider }
    }

}

internal fun Track.canMatchPlaybackSource() = localUri == null && !privateCloud && playbackProvider != null && duration > 0 && artist.isNotBlank() && title.isNotBlank()


internal fun Track.canPlayOfficialPreview() = !privateCloud && localUri == null &&
    playbackProvider == MusicProvider.Netease && id.toLongOrNull()?.let { it > 0 } == true
