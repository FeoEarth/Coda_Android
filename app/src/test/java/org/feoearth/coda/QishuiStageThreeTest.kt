package org.feoearth.coda

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QishuiStageThreeTest {
    private val account = mapOf("userid" to "42", "sessionid" to "synthetic-session", "uid_tt" to "never-send")

    @Test fun httpsMigrationNeverInheritsAnAuthorization() {
        val insecure = "http://signer.example.com/sign"
        assertNull(signerEndpoint(insecure))
        assertNull(signerEndpoint("https://user:password@signer.example.com/sign"))
        assertNull(signerEndpoint("https://signer.example.com/sign?token=abc"))
        assertEquals(DEFAULT_QISHUI_SIGNER, migratedSignerEndpoint(insecure))
        assertEquals("https://signer.example.com/custom", migratedSignerEndpoint(" https://signer.example.com/custom "))
        val policy = SignerPolicy().decision(SignerPurpose.Account, "42", SignerPermission.Allowed)
        assertEquals(SignerPermission.Allowed, policy.permission(SignerPurpose.Account, "42"))
        assertEquals(SignerPermission.Undecided, policy.permission(SignerPurpose.Account, "other"))
        assertEquals(SignerPermission.Undecided, policy.permission(SignerPurpose.Search, null))
    }

    @Test fun anonymousSearchSendsNoCookiesEvenWithASignedInAccount() {
        val access = Access(search = true)
        val transport = transport(access) { request ->
            if (request.url.host == "api.qishui.com") {
                assertNull(request.header("Cookie"))
                assertNull(request.header("Authorization"))
                assertEquals("晴天", request.url.queryParameter("q"))
                """{"result_groups":[]}"""
            } else {
                val data = request.data()
                assertFalse(data.getJSONObject("headers").has("Cookie"))
                assertEquals("GET", data.getString("method"))
                assertEquals("Bearer test-service-token", request.header("Authorization"))
                signature
            }
        }
        assertTrue(transport.search("track", "晴天", "0").has("result_groups"))
        assertEquals(listOf(SignerPurpose.Search to null), access.acquired)
        assertEquals(2, access.requests)
    }

    @Test fun signedAccountRequestSendsOnlyTheRequiredCookieAndPostsTheSignedBody() {
        val access = Access(account = "42")
        val payload = JSONObject().put("track_id", "123").put("media_type", "track")
        val transport = transport(access) { request ->
            if (request.url.host == "api.qishui.com") {
                assertEquals("sessionid=synthetic-session", request.header("Cookie"))
                assertEquals("POST", request.method)
                assertEquals(payload.toString(), request.bodyText())
                assertEquals("sample-signed", request.header("x-helios"))
                assertEquals("test-query", request.url.queryParameter("msToken"))
                assertNull(request.header("Authorization"))
                """{"status_code":0}"""
            } else {
                val sign = request.data()
                val headers = sign.getJSONObject("headers")
                assertEquals("sessionid=synthetic-session", headers.getString("Cookie"))
                assertFalse(sign.toString().contains("never-send"))
                assertEquals(payload.toString(), sign.getString("body"))
                assertTrue(headers.getString("X-SS-STUB").matches(Regex("[0-9A-F]{32}")))
                signature
            }
        }
        transport.request("/luna/pc/track_v2", payload = payload, account = account)
        assertEquals(listOf(SignerPurpose.Account to "42"), access.acquired)
    }

    @Test fun rejectedOrRevokedAuthorityNeverStartsTheOfficialPost() {
        val access = Access(search = true)
        val denied = transport(access) { error("unauthorized cookie was sent") }
        assertThrows(SignerConsentRequired::class.java) {
            denied.request("/luna/pc/track_v2", payload = JSONObject(), account = account)
        }
        assertEquals(0, access.requests)
        val allowed = Access(account = "42")
        val revoked = transport(allowed) { address ->
            assertEquals("signer.example.com", address.url.host)
            allowed.account = null
            signature
        }
        assertThrows(SignerConfigurationChanged::class.java) {
            revoked.request("/luna/pc/track_v2", payload = JSONObject(), account = account)
        }
        assertEquals(1, allowed.requests)
    }

    @Test fun streamIdentityDurationAndEntitlementAreVerifiedTogether() {
        fun response(duration: Int, range: JSONObject? = null, authentication: String? = null): JSONObject {
            val track = JSONObject().put("id", "123").put("duration", 205_000)
            if (range != null) track.put("playable_range", range)
            val audio = JSONObject().put("duration", duration).put("main_url", "https://v1.douyinvod.com/full.m4a")
            if (authentication != null) audio.put("play_auth", authentication)
            return JSONObject().put("track", track).put("track_player", JSONObject().put("video_model", JSONArray().put(audio)))
        }
        val valid = response(205)
        assertEquals(205_000L, Qishui.playbackResources("123", valid, 205_000, signed = false).single().durationMs)
        assertThrows(TrackUnavailable::class.java) { Qishui.playbackResources("124", valid, 205_000, signed = false) }
        assertThrows(TrackUnavailable::class.java) {
            Qishui.playbackResources("123", response(30), 205_000, signed = true)
        }
        assertThrows(TrackUnavailable::class.java) {
            Qishui.playbackResources("123", response(205, JSONObject().put("start", 15_000).put("duration", 30_000)),
                205_000, signed = true)
        }
        val protected = response(205, authentication = "synthetic-auth")
        assertThrows(TrackUnavailable::class.java) { Qishui.playbackResources("123", protected, 205_000, signed = false) }
        assertEquals("synthetic-auth", Qishui.playbackResources("123", protected, 205_000, signed = true).single().playAuth)
    }

    @Test fun parsesOfficialSessionRotationAndUsesServerSceneIdentity() {
        assertEquals("fresh-session", Qishui.profileCookieUpdates(listOf("sessionid=fresh-session; Secure; Path=/"))["sessionid"])
        assertNull(Qishui.profileCookieUpdates(listOf("sessionid=removed; Max-Age=0", "unrelated=discard; Secure"))["sessionid"])
        val response = JSONObject("""{"feed_mode_block":[{"feed_mode":[
            {"text":"通勤","entity":{"feed_scene_mode":{"sub_queue_type":"commute","scene_mode_id":37}}},
            {"text":"重复","entity":{"feed_scene_mode":{"sub_queue_type":"commute","scene_mode_id":38}}}
        ]}]}""")
        val scenes = QishuiDiscovery.parseScenes(response)
        assertEquals(listOf("default", "familiar", "fresh", "commute"), scenes.map(QishuiScene::mode))
        val (path, payload) = QishuiDiscovery.feedRequest(QishuiFeedState(QishuiFeed.Scene(scenes.last()), 100, count = 1),
            listOf(QishuiPlayed("123", 120_000, 220_000)))
        assertEquals("/luna/pc/feed/song-tab", path)
        assertFalse(payload.getBoolean("is_first_request"))
        assertEquals(37, payload.getJSONObject("feed_preference").getInt("scene_mode_id"))
        assertEquals(2, payload.getJSONObject("feed_counts").getInt("mix_session_count"))
        assertEquals(120_000L, payload.getJSONArray("played_media").getJSONObject(0).getLong("played_mills"))
        assertThrows(IllegalArgumentException::class.java) { QishuiLibrary.validatedName("歌".repeat(31)) }
        assertEquals("🎵".repeat(30), QishuiLibrary.validatedName("🎵".repeat(30)))
    }

    @Test fun passportKeepsOnlyFirstPartySessionCookiesAndNormalizesTheSessionAlias() {
        val issued = mapOf("sessionid_ss" to "confirmed", "sid_guard" to "guard", "unknown" to "discard")
        val login = requireNotNull(qishuiLoginCredentials(issued))
        assertEquals("confirmed", login["sessionid"])
        assertEquals("sessionid_ss=confirmed; sid_guard=guard", login["cookie"])
        assertEquals(qishuiSessionIdentity(login), qishuiSessionIdentity(login + ("nickname" to "new-name")))
        assertNull(qishuiLoginCredentials(mapOf("sessionid" to "bad;value")))
    }

    @Test fun unreadableOfficialResponsesAreTransportFailuresAndKeepFallbackOpen() {
        assertThrows(java.io.IOException::class.java) { Qishui.decodeResponse("") }
        assertThrows(java.io.IOException::class.java) { Qishui.decodeResponse("<html>Unavailable</html>") }
        assertEquals(0, Qishui.decodeResponse("""{"status_code":0}""").getInt("status_code"))
    }

    private fun transport(access: Access, server: (Request) -> String): QishuiSignedClient {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val data = server(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(data.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return QishuiSignedClient(access, { account }, client) { 1_700_000_000_000L }
    }

    private fun Request.bodyText(): String = Buffer().also { buffer -> body?.writeTo(buffer) }.readUtf8()
    private fun Request.data() = JSONObject(bodyText())

    private class Access(private val search: Boolean = false, var account: String? = null) : SignerAccess {
        val acquired = mutableListOf<Pair<SignerPurpose, String?>>()
        var requests = 0
        override fun acquire(purpose: SignerPurpose, account: String?): SignerGrant {
            acquired += purpose to account
            if (!(if (purpose == SignerPurpose.Search) search else account != null && account == this.account)) {
                throw SignerConsentRequired(purpose)
            }
            return SignerGrant("https://signer.example.com/sign", "test-service-token", 1, purpose, account)
        }
        override fun check(grant: SignerGrant) {
            if (grant.purpose == SignerPurpose.Account && grant.account != account) throw SignerConfigurationChanged()
        }
        override fun begin(grant: SignerGrant, call: Call) { check(grant); requests++ }
        override fun end(call: Call) = Unit
    }

    private companion object {
        const val signature = """{"ok":true,"headers":{"X-Helios":"sample-signed","x-medusa":"sample-protected"},"ms_token":"test-query"}"""
    }
}
