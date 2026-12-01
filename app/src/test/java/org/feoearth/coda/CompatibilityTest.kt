package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CompatibilityTest {
    @Test
    fun eapiRequestMatchesReferenceEncryption() {
        val payload = """{"ids":"[139774]","level":"standard","encodeType":"mp3","e_r":false}"""
        assertEquals(REFERENCE, NeteaseCrypto.eapi("/api/song/enhance/player/url/v1", payload))
    }

    @Test
    fun parsesBothTrackShapesAndKeeps64BitIds() {
        val modern = JSONObject("""{"id":3448545613,"name":"曲名","ar":[{"name":"歌手"}],"al":{"name":"专辑","picUrl":"http://example.org/a.png"},"dt":120000}""")
        val legacy = JSONObject("""{"id":3448545613,"name":"曲名","artists":[{"name":"歌手"}],"album":{"name":"专辑","picUrl":"https://example.org/a.png"},"duration":120000}""")
        val track = Track.fromNetease(modern)
        assertEquals("3448545613", track.id)
        assertEquals("https://example.org/a.png", track.artwork)
        assertEquals(track, Track.fromNetease(legacy))
        assertEquals(track, Track.fromJson(track.toJson()))
        assertNull(track.localUri)
    }

    @Test
    fun parsesMultiTagLyricsDropsCreditsAndPreservesDuetLabels() {
        val lines = Lyrics.parse(
            "[offset:+100]\n[00:00.00]作词：某人\n[00:06.20][01:02.123]男：第一句\n[00:12]第二句",
            "[offset:+100]\n[00:06.20]Translation",
        )
        assertEquals(listOf(6300L, 12100L, 62223L), lines.map(LyricLine::time))
        assertEquals("男：第一句", lines.first().text)
        assertEquals("Translation", lines.first().translation)
        assertEquals(-1, Lyrics.activeIndex(lines, 6299))
        assertEquals(0, Lyrics.activeIndex(lines, 6300))
        assertEquals(2, Lyrics.activeIndex(lines, 100000))
    }

    @Test
    fun alignsWordTimingWithOriginalAnnotations() {
        val lines = Lyrics.parse(
            "[00:01.000]第一句", "[00:01.000]Translation",
            "[1100,800](1100,300,0)第一(1400,500,0)句", "[00:01.000]dai ichi",
        )
        assertEquals("第一句", lines.single().text)
        assertEquals("Translation", lines.single().translation)
        assertEquals("dai ichi", lines.single().romanization)
        assertEquals(listOf(1100L, 1400L), lines.single().syllables.map(LyricSyllable::time))
    }

    private companion object {
        const val REFERENCE = "FA90B329E9614F79E79598F37DC2EDB487F00D1BC4C9B24CD57E6C318B9073569338432CD7D98D1A3626E997A2C531214C79C30C0AA0F89BAFA9B47720A7DC63B83D00D24CECA2C01F229A64E4D80CBBDF5733349487145214CE210535112FD14131CD238AE23876A0C9FFEE59E2F58620FD04CD2D7877C7F10705777D8978A41A7B7E3852C3745F09274ED8F07EC3A2ADDC322B9AACC5FDD2C4A334AE0CF578"
    }
}
