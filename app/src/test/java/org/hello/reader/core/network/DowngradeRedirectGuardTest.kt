package org.hello.reader.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.hello.reader.core.data.ConnectionError
import org.hello.reader.core.data.ConnectionResult
import org.hello.reader.core.data.ServerConnectionRepository
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.security.SecurityVaultImpl
import org.hello.reader.testing.InMemorySharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class DowngradeRedirectGuardTest {

    private lateinit var httpsServer: MockWebServer
    private lateinit var httpServer: MockWebServer
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        val keystoreStream = javaClass.classLoader!!.getResourceAsStream("test_keystore.p12")
            ?: error("test_keystore.p12 not found in test resources")
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            keystoreStream.use { load(it, "password".toCharArray()) }
        }

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, "password".toCharArray())
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, tmf.trustManagers, null)
        }
        val trustManager = tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager

        httpsServer = MockWebServer().apply {
            useHttps(sslContext.socketFactory, false)
            start()
        }

        httpServer = MockWebServer().apply {
            start()
        }

        val authInterceptor = ServerAuthInterceptor(
            profileProvider = {
                ServerProfile(
                    id = "test-prof",
                    name = "Test Server",
                    baseUrl = httpsServer.url("/").toString().trimEnd('/'),
                    authToken = "secret-token-xyz",
                    userId = "user-1",
                    username = "reader",
                )
            },
            onAuthExpired = {},
        )

        client = NetworkModule.okHttpClient(
            authInterceptor = authInterceptor,
            enableLogging = false,
        ).newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .build()
    }

    @After
    fun tearDown() {
        httpsServer.shutdown()
        httpServer.shutdown()
    }

    @Test
    fun `https server redirecting to http throws DowngradeRedirectException and sends 0 bytes to plain server`() {
        httpsServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", httpServer.url("/insecure_endpoint").toString()),
        )

        val request = Request.Builder()
            .url(httpsServer.url("/secure_endpoint"))
            .header("Authorization", "Bearer secret-token-xyz")
            .build()

        val ex = assertThrows(DowngradeRedirectException::class.java) {
            client.newCall(request).execute()
        }

        assertTrue(
            "Exception message must describe downgrade redirect: ${ex.message}",
            ex.message!!.contains("Downgrade redirect from HTTPS to HTTP blocked"),
        )

        // Prove plain http server received zero requests (no tokens or bytes sent over cleartext http)
        assertEquals(0, httpServer.requestCount)
    }

    @Test
    fun `http server upgrading to https is followed and succeeds`() {
        httpServer.enqueue(
            MockResponse()
                .setResponseCode(301)
                .setHeader("Location", httpsServer.url("/secure_upgraded").toString()),
        )
        httpsServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"status":"upgraded_ok"}"""),
        )

        val request = Request.Builder()
            .url(httpServer.url("/plain_start"))
            .header("Authorization", "Bearer plain-start-token")
            .build()

        val response = client.newCall(request).execute()
        assertEquals(200, response.code)
        assertEquals("""{"status":"upgraded_ok"}""", response.body?.string())

        assertEquals(1, httpServer.requestCount)
        val plainReq = httpServer.takeRequest()
        assertEquals("/plain_start", plainReq.path)

        assertEquals(1, httpsServer.requestCount)
        val secureReq = httpsServer.takeRequest()
        assertEquals("/secure_upgraded", secureReq.path)

        // Record whether Authorization was present on the https hop
        val authOnHttpsHop = secureReq.getHeader("Authorization")
        println("SU3 TEST RECORD: Authorization header on https upgrade hop: $authOnHttpsHop")
        // Expected: OkHttp strips cross-scheme/port Authorization header for security
        assertNull("OkHttp must strip Authorization when scheme/port change on redirect", authOnHttpsHop)
    }

    @Test
    fun `same-scheme https to https redirects are followed and succeed`() {
        httpsServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", httpsServer.url("/second_hop").toString()),
        )
        httpsServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/plain")
                .setBody("same_scheme_success"),
        )

        val request = Request.Builder()
            .url(httpsServer.url("/first_hop"))
            .build()

        val response = client.newCall(request).execute()
        assertEquals(200, response.code)
        assertEquals("same_scheme_success", response.body?.string())
        assertEquals(2, httpsServer.requestCount)
    }

    @Test
    fun `ServerConnectionRepository maps DowngradeRedirectException to DowngradeBlocked with user message`() = runTest {
        httpsServer.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", httpServer.url("/insecure_endpoint").toString()),
        )

        val repo = ServerConnectionRepository(
            api = NetworkModule.storytellerApi(client),
            vault = SecurityVaultImpl(InMemorySharedPreferences(), Dispatchers.Unconfined),
        )

        val result = repo.checkHealth(httpsServer.url("/").toString().trimEnd('/'))
        assertTrue("Result must be failure: $result", result is ConnectionResult.Failure)

        val error = (result as ConnectionResult.Failure).error
        assertEquals(ConnectionError.DowngradeBlocked, error)
        assertEquals(
            "Your server tried to switch to an unencrypted (http) connection. Hello blocked it to protect your login.",
            error.message,
        )
    }
}
