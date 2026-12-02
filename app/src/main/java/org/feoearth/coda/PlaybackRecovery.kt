package org.feoearth.coda

internal enum class PlaybackAttempt(val provider: MusicProvider? = null) {
    Official,
    Refresh,
    Custom,
    Netease(MusicProvider.Netease),
    QQ(MusicProvider.QQ),
    Kugou(MusicProvider.Kugou),
    Bodian(MusicProvider.Bodian),
    Preview;

    fun next(
        track: Track, unavailable: Boolean, customEnabled: Boolean, alternatesEnabled: Boolean,
    ): PlaybackAttempt? {
        if (track.localUri != null) return null
        val original = when (track.id.substringBefore(':', "")) {
            "qq" -> MusicProvider.QQ
            "kugou" -> MusicProvider.Kugou
            "bodian" -> MusicProvider.Bodian
            "qishui" -> MusicProvider.Qishui
            else -> MusicProvider.Netease
        }
        return entries.drop(ordinal + 1).firstOrNull { attempt ->
            when (attempt) {
                Official -> false
                Refresh -> !unavailable
                Custom -> customEnabled && original != MusicProvider.Qishui
                Preview -> original == MusicProvider.Netease && track.id.toLongOrNull()?.let { it > 0 } == true
                else -> alternatesEnabled && track.canMatchPlaybackSource() && attempt.provider != original
            }
        }
    }
}

internal fun Track.canMatchPlaybackSource() = duration > 0 && artist.isNotBlank() && title.isNotBlank()
