package org.hello.reader.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.hello.reader.core.model.ServerProfile
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Thrown before ANY bytes go to a public plain-http server the user hasn't consented to (SU8). */
class InsecureHttpBlockedException(val origin: String) :
    IOException("Unencrypted connection to $origin needs the user's consent first")

/**
 * SU8 consent rules (fail-closed):
 * - A saved profile counts as consented only if its [ServerProfile.insecureHttpAckMajor] equals
 *   the app's current major version (a major update asks again; a changed address is a new profile).
 * - During setup (before a profile exists) the ticked checkbox is held in memory for that origin.
 * - Missing, stale or unreadable consent means NOT consented.
 */
object InsecureHttpConsent {

    private val pendingSetupOrigins = ConcurrentHashMap.newKeySet<String>()

    fun origin(url: HttpUrl): String = "${url.scheme}://${url.host}:${url.port}"

    fun origin(baseUrl: String): String? = baseUrl.toHttpUrlOrNull()?.let(::origin)

    /** The user ticked the checkbox on the setup screen for [baseUrl]. */
    fun acknowledgeForSetup(baseUrl: String) {
        origin(baseUrl)?.let(pendingSetupOrigins::add)
    }

    fun withdrawSetup(baseUrl: String) {
        origin(baseUrl)?.let(pendingSetupOrigins::remove)
    }

    fun hasSetupConsent(baseUrl: String): Boolean = origin(baseUrl)?.let(pendingSetupOrigins::contains) == true

    fun majorVersion(versionName: String): Int = versionName.substringBefore('.').trim().toIntOrNull() ?: 0

    fun profileConsented(profile: ServerProfile, currentMajor: Int): Boolean =
        profile.insecureHttpAckMajor == currentMajor

    /** True if a request to [url] may be sent. Plain http to a public host needs consent. */
    fun isAllowed(url: HttpUrl, profile: ServerProfile?, currentMajor: Int): Boolean {
        if (!NetworkPolicy.requiresConsent(url)) return true
        val target = origin(url)
        if (profile != null && origin(profile.baseUrl) == target && profileConsented(profile, currentMajor)) return true
        return pendingSetupOrigins.contains(target)
    }

    internal fun clearForTests() = pendingSetupOrigins.clear()
}
