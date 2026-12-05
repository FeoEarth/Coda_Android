package org.feoearth.coda

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CompatibilityTest {
    @Test
    fun radarTilesKeepTheProvidersOrderAndOnlyLinkToValidPlaylists() {
        fun item(id: String, title: String, valid: Boolean = true) = JSONObject()
            .put("resources", org.json.JSONArray().put(JSONObject().put("resourceId", id).put("resourceType", "playlist").put("valid", valid)))
            .put("uiElement", JSONObject().put("mainTitle", JSONObject().put("title", title)))
        val items = org.json.JSONArray().put(item("2", "一首歌 | 私人雷达")).put(item("4", "风格雷达 | 推荐歌曲"))
            .put(item("0", "缺少歌单")).put(item("2", "重复")).put(item("8", "已下架", false))
        val blocks = org.json.JSONArray().put(JSONObject().put("code", "ANOTHER_MODULE").put("creatives", items))
            .put(JSONObject().put("code", "CUSTOMIZE_PLAYLIST_MGC").put("creatives", items))
        val radars = Netease.radarEntries(JSONObject().put("data", JSONObject().put("blocks", blocks)))
        assertEquals(listOf(2L, 4L), radars.map { it.id })
        assertEquals(listOf("私人雷达", "风格雷达"), radars.map { it.title })
        assertEquals(listOf("一首歌", "推荐歌曲"), radars.map { it.subtitle })
    }

    @Test
    fun offlineResumesAtVerifiedHttpOffsetAndChecksEntireAudio() = kotlinx.coroutines.runBlocking {
        val audio = "Coda test audio".toByteArray()
        val checksum = java.security.MessageDigest.getInstance("MD5").digest(audio)
            .joinToString("") { "%02x".format(it) }
        val captures = java.util.concurrent.LinkedBlockingQueue<String>()
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5_000
        val reply = Thread {
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val input = socket.getInputStream().bufferedReader()
                val headers = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                captures.offer(headers.firstOrNull { it.startsWith("Range:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim().orEmpty())
                val output = socket.getOutputStream()
                output.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 4-${audio.lastIndex}/${audio.size}\r\n" +
                    "Content-Length: ${audio.size - 4}\r\nConnection: close\r\n\r\n").toByteArray())
                output.write(audio, 4, audio.size - 4)
            }
        }.apply { start() }
        val file = java.io.File.createTempFile("coda-audio-", ".part")
        try {
            file.writeBytes(audio.copyOf(4))
            val resource = DownloadResource(java.net.URI("http://127.0.0.1:${server.localPort}/audio"), audio.size.toLong(), checksum)
            val progress = mutableListOf<Int>()
            AudioTransfer(resource, file).download { progress.add(it) }
            assertEquals("bytes=4-", captures.poll())
            assertEquals(100, progress.last())
            assertArrayEquals(audio, file.readBytes())
            assertEquals(false, AudioTransfer.matchesRange("bytes 3-${audio.lastIndex}/${audio.size}", 4, audio.size.toLong()))
        } finally {
            file.delete()
            server.close()
            reply.join(5_000)
        }
    }

    @Test
    fun kugouOfflineResourceRejectsPreviewsAndMissingIntegrityMetadata() {
        val track = Track("kugou:${"c".repeat(32)}", "Title", "Artist", "Album", null, 180_000)
        val asset = JSONObject("""{"status":1,"error_code":0,"data":{"play_url":"https://example.org/song.flac","extName":"flac","timeLength":180,"fileSize":4096,"fileHash":"${"a".repeat(32)}"}}""")
        assertEquals(4096L, Kugou.downloadResource(asset, track)?.bytes)
        val data = asset.getJSONObject("data")
        data.put("isFreePart", 1)
        assertNull(Kugou.downloadResource(asset, track))
        data.put("isFreePart", 0).put("timeLength", 30)
        assertNull(Kugou.downloadResource(asset, track))
        data.put("timeLength", 180).remove("fileHash")
        assertNull(Kugou.downloadResource(asset, track))
    }

    @Test
    fun kugouKrcKeepsLineAndWordTimingAndTranslationIndices() {
        val language = java.util.Base64.getEncoder().encodeToString(
            """{"content":[{"type":1,"lyricContent":[["//"],["Translation"]]}]}""".toByteArray()
        )
        val krc = "[language:$language]\n[1000,800]<100,200,0>首<300,400,0>句\n[2450,400]<0,400,0>词"
        val decoded = KugouLyrics.parse(krc)
        val lines = Lyrics.parse(decoded.original, decoded.translation, decoded.timed)
        assertEquals(listOf(1100L, 1300L), lines.first().syllables.map(LyricSyllable::time))
        assertEquals("首句", lines.first().text)
        assertNull(lines.first().translation)
        assertEquals("Translation", lines.last().translation)
    }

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
        val timeline = LyricPlaybackTimeline(lines)
        assertEquals(-1, timeline.position(6.099).focus)
        assertEquals(0, timeline.position(6.100).focus)
        assertEquals(2, timeline.position(100.0).focus)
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

    @Test
    fun qishuiKeepsLongIdentifiersAndRejectsMismatchedTransferAccounts() {
        val valid = """{"format":"coda-login","version":1,"accounts":[{"provider":"qishui","id":"qishui:7707574371884632065","userID":"7707574371884632065","credentials":{"userid":"7707574371884632065","sessionid":"fictional-example"}}]}"""
        assertEquals("7707574371884632065", readQishuiTransfer(valid)["userid"])
        assertThrows(java.io.IOException::class.java) {
            readQishuiTransfer(valid.replace("qishui:7707574371884632065", "qishui:8000"))
        }
        assertEquals("[1000,2000](1250,500,0)词", Qishui.adaptLyrics("[1000,2000]<250,500,0>词", "").timed)
    }

    @Test
    fun bodianKeepsDuplicateTimestampAsTranslation() {
        val lyrics = Bodian.decodeLyrics("[kuwo:13]\n[00:03.200]<100,0>首<200,0>句\n[00:03.200]Translation")
        assertEquals("[00:03.200]首句", lyrics.original)
        assertEquals("[00:03.200]Translation", lyrics.translation)
        assertEquals("[3200,200](3250,50,0)首(3300,100,0)句", lyrics.timed)
    }

    @Test
    fun qqReadsCallbacksAsDataAndLimitsRedirectsToQq() {
        val answer = "ptuiCB('0','0','https://graph.qq.com/oauth2.0/login_jump','','已扫码','示例');"
        assertEquals("https://graph.qq.com/oauth2.0/login_jump", QQLogin.parseCallback(answer)[2])
        assertEquals(emptyList<String>(), QQLogin.parseCallback("alert('0')"))
        assertEquals(false, QQLogin.qqURL(java.net.URI("https://qq.com.example.org/oauth")))
        assertEquals(true, QQLogin.qqURL(java.net.URI("https://graph.qq.com/oauth2.0/login_jump")))
    }

    @Test
    fun lxUsesUpstreamPreludeAndResolvesThroughMusicUrlEvent() {
        val prelude = java.io.File("src/main/assets/lx-host.js").readText()
        val script = """
            lx.on(lx.EVENT_NAMES.request, command => command.info.musicInfo.songmid === '139774'
              ? 'https://audio.example.com/sample.mp3' : null)
            lx.send(lx.EVENT_NAMES.inited, { sources: { wy: {
              type: 'music', actions: ['musicUrl'], qualitys: ['128k']
            } } })
        """.trimIndent()
        val musicInfo = JSONObject().put("songmid", "139774")
        assertEquals("https://audio.example.com/sample.mp3",
            LxRuntime(prelude, script, "wy", musicInfo).resolve()?.toString())
    }

    @Test
    fun lxQualitySwitchRequestsTheServingScriptsOwnDeclaredToken() {
        val prelude = java.io.File("src/main/assets/lx-host.js").readText()
        val script = """
            lx.on(lx.EVENT_NAMES.request, command => 'https://audio.example.com/' + command.info.type)
            lx.send(lx.EVENT_NAMES.inited, { sources: { wy: {
              type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac']
            } } })
        """.trimIndent()
        fun resolve(quality: AudioQuality, exact: Boolean = false) =
            LxRuntime(prelude, script, "wy", JSONObject().put("songmid", "17")).resolve(quality, exact)?.path
        assertEquals("/128k", resolve(AudioQuality.Standard))
        assertEquals("/320k", resolve(AudioQuality.Extra))
        assertEquals("/flac", resolve(AudioQuality.HiRes))
        assertEquals(null, resolve(AudioQuality.HiRes, exact = true))
    }

    @Test
    fun qishuiMp4RestoresAnAuthorizedAudioSample() {
        fun number(value: Int) = java.nio.ByteBuffer.allocate(4).putInt(value).array()
        fun box(type: String, data: ByteArray) = number(data.size + 8) + type.toByteArray() + data
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(8) { (32 + it).toByte() }
        val plaintext = "test audio sample".toByteArray()
        val cipher = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.IvParameterSpec(iv + ByteArray(8)))
        val encrypted = cipher.doFinal(plaintext)
        val entry = box("enca", ByteArray(28))
        val table = box("stbl", box("stsz", number(0) + number(encrypted.size) + number(1)) +
            box("stsd", number(0) + number(1) + entry) + box("senc", number(0) + number(1) + iv))
        val file = box("moov", box("trak", box("mdia", box("minf", table)))) + box("mdat", encrypted)
        val output = java.io.ByteArrayOutputStream()
        QishuiAudio.decrypt(file, output, key)
        val restored = output.toByteArray()
        assertArrayEquals(plaintext, restored.takeLast(plaintext.size).toByteArray())
        assertEquals(true, String(restored, Charsets.ISO_8859_1).contains("mp4a"))
        assertThrows(java.io.IOException::class.java) {
            QishuiAudio.decrypt(file.dropLast(1).toByteArray(), java.io.ByteArrayOutputStream(), key)
        }
    }

    @Test
    fun alternateSourcesOnlyMatchTheSameRecording() {
        val original = Track("1", "ONE", "甲 / 乙", duration = 181_000)
        val live = Track("qq:1", "ONE (Live)", "甲 / 乙", duration = 181_000)
        val differentPerformer = Track("qq:2", "ONE", "甲", duration = 181_000)
        val same = Track("qq:3", "ＯＮＥ", "乙、甲", duration = 180_000)
        assertEquals(same, TrackMatch.find(original, listOf(live, differentPerformer, same)))
        assertNull(TrackMatch.find(original, listOf(same.copy(duration = 120_000))))
    }

    @Test
    fun handoffUsesUpstreamQueueReferencesAndRejectsAnotherAccount() {
        val first = Track("139774", "测试音频", "歌手", duration = 190_000)
        val second = first.copy(id = "3448545613", title = "第二首")
        val tracks = listOf(first, second, first)
        val device = "C65858A0-887D-4D95-BCB3-0E71B997C226"
        val revision = "64EE58A0-887D-4D95-BCB3-0E71B997C225"
        val raw = HandoffCodec.offer(tracks, 1, 10100, "all", 12, device, "Android", revision, 6)
        val queue = HandoffCodec.encodeQueue(tracks, 12)
        assertEquals(2, queue.getJSONArray("tracks").length())
        val offer = requireNotNull(HandoffCodec.parseOffer(raw, device, 12))
        assertEquals(10100L, offer.position)
        assertEquals(1, HandoffCodec.decodeQueue(queue, offer).currentIndex)
        assertEquals(tracks.map { it.copy(artists = listOf(TrackArtist(it.artist))) }, HandoffCodec.decodeQueue(queue, offer).tracks)
        assertThrows(java.io.IOException::class.java) {
            HandoffCodec.encodeQueue(listOf(first.copy(privateCloud = true, cloudAccount = "12")), 12)
        }
        assertNull(HandoffCodec.parseOffer(raw, device, 13))
        assertThrows(java.io.IOException::class.java) {
            HandoffCodec.decodeQueue(queue.put("orderedQueue", org.json.JSONArray("[0,0,0]")), offer)
        }
    }

    @Test
    fun sharedSettingsUseSwiftEnumEnvelopeAndDeterministicRevisionOrder() {
        val device = "C65858A0-887D-4D95-BCB3-0E71B997C226"
        val revision = SettingRevision(5, device)
        val json = PortableSettingsCodec.encode("lossless", revision)
        assertEquals("lossless", json.getJSONObject("value").getJSONObject("string").getString("_0"))
        assertEquals(revision to "lossless", PortableSettingsCodec.decode(PortableSettingsCodec.QUALITY, json))
        assertNull(PortableSettingsCodec.decode(PortableSettingsCodec.TRANSLATION, json))
        val translated = PortableSettingsCodec.encode(true, revision)
        assertEquals(revision to true, PortableSettingsCodec.decode(PortableSettingsCodec.TRANSLATION, translated))
        assertEquals(true, revision > SettingRevision(4, device))
    }

    private companion object {
        const val REFERENCE = "FA90B329E9614F79E79598F37DC2EDB487F00D1BC4C9B24CD57E6C318B9073569338432CD7D98D1A3626E997A2C531214C79C30C0AA0F89BAFA9B47720A7DC63B83D00D24CECA2C01F229A64E4D80CBBDF5733349487145214CE210535112FD14131CD238AE23876A0C9FFEE59E2F58620FD04CD2D7877C7F10705777D8978A41A7B7E3852C3745F09274ED8F07EC3A2ADDC322B9AACC5FDD2C4A334AE0CF578"
    }
}
