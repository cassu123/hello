package org.hello.reader.core.network

import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.network.model.HealthResponseDto
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class LocalRouteTest {

    @After
    fun clear() {
        LocalRoute.clearForTests()
        InsecureHttpConsent.clearForTests()
    }

    private fun profile(local: String? = "http://192.168.1.10:8001", fp: String? = "2.0|a,b", risk: Boolean = true, base: String = "https://reader.example.com") =
        ServerProfile(
            id = "p1", name = "n", baseUrl = base, authToken = "TOKEN", userId = "u", username = "x",
            isActive = true, localUrl = local, localFingerprint = fp, localHttpRiskAccepted = risk,
        )

    @Test
    fun `fingerprint is order and case insensitive for features`() {
        assertEquals("2.0|a,b", LocalRoute.fingerprint(HealthResponseDto("ok", "2.0", null, listOf("B", " a "))))
    }

    @Test
    fun `every gate must hold`() = runTest {
        val ok: suspend (String) -> String? = { "2.0|a,b" }
        assertTrue(LocalRoute.decide(profile(), onUnmeteredWifi = true, probe = ok))
        assertFalse("not on unmetered wifi", LocalRoute.decide(profile(), false, ok))
        assertFalse("public address can't be a home address", LocalRoute.decide(profile(local = "http://reader.example.com"), true, ok))
        assertFalse("no setup fingerprint", LocalRoute.decide(profile(fp = null), true, ok))
        assertFalse("http needs explicit risk acceptance", LocalRoute.decide(profile(risk = false), true, ok))
        assertTrue("https home address needs no risk box", LocalRoute.decide(profile(local = "https://nas.local", risk = false), true, ok))
        assertFalse("no answer in time", LocalRoute.decide(profile(), true) { null })
        assertFalse("different server/version", LocalRoute.decide(profile(), true) { "3.0|a,b" })
        assertFalse("no home address set", LocalRoute.decide(profile(local = null), true, ok))
    }

    @Test
    fun `effective base only switches to the verified home address`() {
        val p = profile()
        assertEquals(p.baseUrl, LocalRoute.effectiveBaseUrl(p))
        LocalRoute.setActive(p.id, p.localUrl)
        assertEquals(p.localUrl, LocalRoute.effectiveBaseUrl(p))
        assertEquals("a stale active entry for another address is ignored", p.baseUrl,
            LocalRoute.effectiveBaseUrl(p.copy(localUrl = "http://192.168.1.99")))
        LocalRoute.setActive(p.id, null)
        assertEquals(p.baseUrl, LocalRoute.effectiveBaseUrl(p))
    }

    private fun dns(vararg ips: String) = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = ips.map { InetAddress.getByName(it) }
    }

    @Test
    fun `a home NAME must resolve to a home address`() {
        try {
            HomeNameDns(dns("8.8.8.8")).lookup("nas.local")
            fail("expected UnknownHostException")
        } catch (_: UnknownHostException) {
        }
        assertEquals(listOf(InetAddress.getByName("192.168.1.10")), HomeNameDns(dns("8.8.8.8", "192.168.1.10")).lookup("nas.local"))
        assertEquals(1, HomeNameDns(dns("100.101.102.103")).lookup("box.tail1.ts.net").size)
        assertEquals("public names resolve as usual", 1, HomeNameDns(dns("93.184.216.34")).lookup("reader.example.com").size)
        assertFalse(HomeNameDns.isLocalByName("192.168.1.10"))
    }

    @Test
    fun `interceptor sends profile requests (with token) to the verified home address`() {
        val remote = MockWebServer().apply { start() }
        val home = MockWebServer().apply { start() }
        try {
            val p = profile(base = remote.url("/").toString().trimEnd('/'), local = home.url("/").toString().trimEnd('/'))
            val client = OkHttpClient.Builder().addInterceptor(ServerAuthInterceptor({ p }, currentMajorVersion = 1) {}).build()
            fun call() = client.newCall(Request.Builder().url(ServerAuthInterceptor.PLACEHOLDER_BASE_URL + "api/books").build()).execute().close()

            remote.enqueue(MockResponse().setBody("[]")); call()
            assertEquals(1, remote.requestCount); assertEquals(0, home.requestCount)

            LocalRoute.setActive(p.id, p.localUrl)
            home.enqueue(MockResponse().setBody("[]")); call()
            assertEquals(1, home.requestCount)
            assertEquals("Bearer TOKEN", home.takeRequest().getHeader("Authorization"))
        } finally {
            remote.shutdown(); home.shutdown()
        }
    }
}
