package org.hello.reader.core.network

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Thrown when an HTTPS request receives a redirect response pointing to an unencrypted HTTP URL.
 * Blocking the redirect prevents credentials, bearer tokens, or sensitive payload bytes from
 * being leaked over plain HTTP.
 */
class DowngradeRedirectException(message: String) : IOException(message)

/**
 * Network interceptor guarding against HTTPS-to-HTTP downgrade redirects.
 *
 * Placed as an [okhttp3.OkHttpClient.Builder.addNetworkInterceptor], it inspects each individual
 * network hop before OkHttp's RetryAndFollowUpInterceptor can execute a redirect. If an HTTPS
 * request receives a redirect (300, 301, 302, 303, 307, 308) whose Location header resolves to
 * an unencrypted "http" scheme, the response body is closed and a [DowngradeRedirectException] is thrown.
 *
 * Upgrades (HTTP -> HTTPS) and same-scheme redirects (HTTPS -> HTTPS or HTTP -> HTTP) are permitted.
 */
object DowngradeRedirectGuard : Interceptor {

    private val REDIRECT_STATUS_CODES = setOf(300, 301, 302, 303, 307, 308)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (request.url.isHttps && (response.isRedirect || response.code in REDIRECT_STATUS_CODES)) {
            val location = response.header("Location")
            if (!location.isNullOrBlank()) {
                val targetUrl = response.request.url.resolve(location)
                if (targetUrl != null && targetUrl.scheme.equals("http", ignoreCase = true)) {
                    response.close()
                    throw DowngradeRedirectException(
                        "Downgrade redirect from HTTPS to HTTP blocked: ${request.url} -> $targetUrl"
                    )
                }
            }
        }

        return response
    }
}
