package org.feoearth.coda

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MusicPlatformDirectoryTest {
    private val netease = MusicProvider.Netease
    private val qq = MusicProvider.QQ
    private val kugou = MusicProvider.Kugou
    private val bodian = MusicProvider.Bodian
    private val qishui = MusicProvider.Qishui

    private fun account(provider: MusicProvider, id: String, selected: Boolean = true) =
        SavedMusicAccount(provider, id, id, null, selected)

    @Test fun defaultsUsePriorityAndEnablementIndependentlyOfThePage() {
        val items = listOf(account(netease, "10"), account(qq, "20"), account(qq, "21", false), account(kugou, "30"))
        val initial = PlatformDirectory(order = listOf(qq, kugou, netease, qishui, bodian), pageFilter = bodian)
        assertEquals(MusicRequestContext(qq, "20"), initial.defaultRequest(items))
        assertEquals(bodian, initial.pageFilter)
        val disabled = initial.setEnabled(qq, false)
        assertEquals(listOf(kugou, netease), disabled.activeAccounts(items).map { it.provider })
        assertEquals(MusicRequestContext(kugou, "30"), disabled.defaultRequest(items))
        assertEquals(bodian, disabled.pageFilter)
        val ordered = initial.move(netease, -2)
        assertEquals(MusicRequestContext(netease, "10"), ordered.defaultRequest(items))
        assertEquals(4, items.size)
    }

    @Test fun guestsAffectBrowsingAndNeverAcquireAnAccountIdentity() {
        val initial = PlatformDirectory().setEnabled(kugou, false).toggleGuest(kugou)
        assertTrue(initial.guestEnabled(kugou))
        assertEquals(listOf(kugou), initial.browsingProviders(emptyList()))
        assertEquals(MusicRequestContext(kugou, null), initial.defaultRequest(emptyList()))
        val withAccount = listOf(account(qq, "2"))
        assertEquals(listOf(qq, kugou), initial.browsingProviders(withAccount))
        assertEquals(MusicRequestContext(qq, "2"), initial.defaultRequest(withAccount))
        assertFalse(initial.toggleGuest(kugou).guestEnabled(kugou))
        assertEquals(MusicProvider.entries.toSet(), initial.order.toSet())
    }

    @Test fun oldPrioritiesDiscardDuplicatesAndAppendNewPlatforms() {
        assertEquals(listOf(bodian, qq, netease, kugou, qishui),
            PlatformDirectory.normalize(listOf("bodian", "deprecated", "QQ", "Bodian")))
    }

    @Test fun legacySingleAccountPayloadsPreserveProviderSpecificIdentityAndSecrets() {
        val payloads = mapOf(
            netease to JSONObject().put("coda_uid", "101").put("MUSIC_U", "ne-secret"),
            qq to JSONObject().put("uin", "101").put("qqmusic_key", "qq-secret"),
            kugou to JSONObject().put("userid", "101").put("token", "kg-secret"),
            qishui to JSONObject().put("userid", "101").put("sessionid", "qs-secret"),
            bodian to JSONObject().put("userid", "101").put("token", "bd-secret"),
        )
        val result = payloads.mapValues { (provider, document) -> decodeStoredAccounts(provider, document) }
        assertTrue(result.values.all { it.current == "101" })
        assertEquals("ne-secret", result[netease]?.records?.get("101")?.credentials?.get("MUSIC_U"))
        assertFalse(result[netease]!!.records["101"]!!.credentials.containsKey("coda_uid"))
        assertEquals("bd-secret", result[bodian]?.records?.get("101")?.credentials?.get("token"))
        assertEquals("kg-secret", result[kugou]?.records?.get("101")?.credentials?.get("token"))
    }

    @Test fun detachedRecordsRemainStoredAndInvalidActivePointerIsIgnored() {
        val result = decodeStoredAccounts(bodian, JSONObject("""
            {"active":"missing","accounts":[
                {"id":"1","nickname":"A","credentials":{"userid":"1","token":"a"}},
                {"id":"2","nickname":"B","credentials":{"userid":"2","token":"b"}}
            ]}
        """.trimIndent()))
        assertNull(result.current)
        assertEquals(setOf("1", "2"), result.records.keys)
        assertEquals("b", result.records["2"]?.credentials?.get("token"))
    }

    @Test fun qrForegroundDefersCommitAndResumesAWaitingPollImmediately() = runBlocking {
        val foreground = AccountLoginForeground(true)
        val next = CompletableDeferred<Unit>()
        val polling = launch(start = CoroutineStart.UNDISPATCHED) {
            foreground.pause(60_000)
            next.complete(Unit)
        }
        foreground.setActive(false)
        yield()
        assertFalse(next.isCompleted)
        foreground.setActive(true)
        polling.join()
        assertTrue(next.isCompleted)

        foreground.setActive(false)
        var committed = 0
        val saving = launch(start = CoroutineStart.UNDISPATCHED) { foreground.finish { committed++ } }
        assertEquals(0, committed)
        foreground.setActive(true)
        saving.join()
        assertEquals(1, committed)
    }

    @Test fun terminalLoginFailuresAreNotRetried() = runBlocking {
        val foreground = AccountLoginForeground(true)
        var attempts = 0
        val outcome = runCatching { foreground.finish { attempts++; throw IOException("cancelled by provider") } }
        assertTrue(outcome.isFailure)
        assertEquals(1, attempts)
        assertTrue(SocketTimeoutException().isTransientLoginNetworkError())
    }

    @Test fun qishuiUsesTheOfficialMobileScannerAndPreservesPlusInToken() {
        val scan = qishuiScanUrl("https://bff-pc.qishui.com/sdk-next/?token=ab%2Bcd").toHttpUrl()
        assertEquals("/light/invoke/scan_login", scan.encodedPath)
        assertEquals("ab+cd", scan.queryParameter("token"))
        assertTrue(scan.encodedQuery.orEmpty().contains("token=ab%2Bcd"))
        assertTrue(runCatching { qishuiScanUrl("https://bff-pc.qishui.com.evil.example/?token=a") }.isFailure)
    }

    @Test fun avatarsWrapWithoutChangingAccountActivationOrPlatformOrder() {
        val initial = PlatformDirectory()
        assertEquals(listOf(2, 3, 0, 1), (0..3).map { libraryAvatarDepth(it, 2, 4) })
        assertEquals(1f, libraryAvatarAlpha(0), 0f)
        assertEquals(.6f, libraryAvatarAlpha(1), .0001f)
        assertEquals(.45f, libraryAvatarAlpha(2), .0001f)
        assertEquals(0f, libraryAvatarAlpha(3), 0f)
        assertNull(initial.pageFilter)
        assertTrue(initial.disabled.isEmpty())
    }
}
