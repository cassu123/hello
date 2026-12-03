package org.hello.reader.core.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.hello.reader.core.model.ServerProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class NetworkPolicyTest {

    @After
    fun clear() = InsecureHttpConsent.clearForTests()

    @Test
    fun `local hosts`() {
        val local = listOf(
            "10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.1.10",
            "127.0.0.1", "169.254.3.4", "100.64.0.1", "100.127.255.255",
            "localhost", "nas.local", "media.home.arpa", "reader.internal", "box.tail1234.ts.net", "a.localhost",
            "[::1]", "::1", "fd12:3456::1", "fc00::1", "fe80::1", "::ffff:192.168.1.2",
            "3232235778", "0xC0A80102", // 192.168.1.2 as an integer and as hex
        )
        for (h in local) assertTrue("expected local: $h", NetworkPolicy.isLocalHost(h))
    }

    @Test
    fun `public hosts and boundaries`() {
        val public = listOf(
            "8.8.8.8", "172.15.255.255", "172.32.0.0", "192.169.0.1", "11.0.0.1", "100.63.255.255", "100.128.0.0",
            "169.255.0.1", "example.com", "reader.example.com", "nas.lan", "box.home", "local.example.com",
            "2001:4860:4860::8888", "fe00::1", "::ffff:8.8.8.8", "134744072", // 8.8.8.8 as an integer
            "", "999.1.1.1", "1.2.3", "0x1FFFFFFFF",
        )
        for (h in public) assertFalse("expected public: $h", NetworkPolicy.isLocalHost(h))
    }

    @Test
    fun `consent is required only for plain http to a public host`() {
        assertTrue(NetworkPolicy.requiresConsent("http://reader.example.com/".toHttpUrl()))
        assertFalse(NetworkPolicy.requiresConsent("https://reader.example.com/".toHttpUrl()))
        assertFalse(NetworkPolicy.requiresConsent("http://192.168.1.10:8001/".toHttpUrl()))
    }

    private fun profile(base: String, ack: Int?) = ServerProfile(
        id = "p", name = "n", baseUrl = base, authToken = "SECRET", userId = "u", username = "x",
        isActive = true, insecureHttpAckMajor = ack,
    )

    @Test
    fun `consent rules are fail-closed`() {
        val url = "http://203.0.113.5:8001/api/books".toHttpUrl()
        assertFalse(InsecureHttpConsent.isAllowed(url, null, 1))
        assertFalse(InsecureHttpConsent.isAllowed(url, profile("http://203.0.113.5:8001", null), 1))
        assertFalse("stale major version needs re-consent", InsecureHttpConsent.isAllowed(url, profile("http://203.0.113.5:8001", 0), 1))
        assertFalse("consent for another origin doesn't count", InsecureHttpConsent.isAllowed(url, profile("http://203.0.113.9:8001", 1), 1))
        assertTrue(InsecureHttpConsent.isAllowed(url, profile("http://203.0.113.5:8001", 1), 1))
        InsecureHttpConsent.acknowledgeForSetup("http://203.0.113.5:8001")
        assertTrue("setup consent allows the same origin", InsecureHttpConsent.isAllowed(url, null, 1))
        InsecureHttpConsent.withdrawSetup("http://203.0.113.5:8001")
        assertFalse(InsecureHttpConsent.isAllowed(url, null, 1))
        assertEquals(1, InsecureHttpConsent.majorVersion("1.1.5"))
    }

    private fun client(profile: ServerProfile?) = OkHttpClient.Builder()
        .addInterceptor(ServerAuthInterceptor({ profile }, currentMajorVersion = 1) {})
        .connectTimeout(300, TimeUnit.MILLISECONDS)
        .build()

    @Test
    fun `interceptor blocks login POST and token requests to a public http server without consent`() {
        // TEST-NET-3 address: public, never routable. A block must happen before any connect attempt.
        val login = Request.Builder().url("http://203.0.113.5:8001/api/token")
            .post("username=u&password=hunter2".toRequestBody()).build()
        try {
            client(null).newCall(login).execute()
            fail("expected InsecureHttpBlockedException")
        } catch (e: InsecureHttpBlockedException) {
            assertEquals("http://203.0.113.5:8001", e.origin)
        }
        val tokenCall = Request.Builder().url("http://203.0.113.5:8001/api/books").build()
        try {
            client(profile("http://203.0.113.5:8001", null)).newCall(tokenCall).execute()
            fail("expected InsecureHttpBlockedException")
        } catch (_: InsecureHttpBlockedException) {
        }
    }

    @Test
    fun `with consent the interceptor lets the request through (it then fails to connect, not blocked)`() {
        val req = Request.Builder().url("http://203.0.113.5:8001/api/books").build()
        val e = runCatching { client(profile("http://203.0.113.5:8001", 1)).newCall(req).execute() }.exceptionOrNull()
        assertNotEquals(InsecureHttpBlockedException::class, e?.let { it::class })
    }
}
