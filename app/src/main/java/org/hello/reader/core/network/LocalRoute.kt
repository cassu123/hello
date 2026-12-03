package org.hello.reader.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.network.model.HealthResponseDto

/**
 * SU9: decides whether a profile's optional home address is used instead of its main address.
 *
 * All must hold: the phone is on unmetered Wi-Fi (checked without location permission), the
 * address is a home-network address, http home addresses have the user's explicit risk
 * acceptance, and a quick status check answers in time with the same version + features recorded
 * at setup. Otherwise the main address is used.
 *
 * Honest limit: the status check is a liveness/consistency check, NOT proof of identity (that
 * data is public). On plain http at home the user is trusting their home network.
 */
object LocalRoute {

    const val PROBE_TIMEOUT_MS = 1_500L

    private val _activeLocal = MutableStateFlow<Map<String, String>>(emptyMap())
    /** profileId -> verified home base URL currently in use. */
    val activeLocal: StateFlow<Map<String, String>> = _activeLocal.asStateFlow()

    fun fingerprint(health: HealthResponseDto): String =
        (health.version ?: "") + "|" + health.features.map { it.trim().lowercase() }.sorted().joinToString(",")

    /** Static eligibility (no network): a well-formed home address, with risk acceptance if http. */
    fun isEligible(profile: ServerProfile): Boolean {
        val local = profile.localUrl?.toHttpUrlOrNull() ?: return false
        if (profile.localFingerprint.isNullOrBlank()) return false
        if (!NetworkPolicy.isLocalHost(local.host)) return false
        if (!local.isHttps && !profile.localHttpRiskAccepted) return false
        return true
    }

    /**
     * Pure decision, unit-tested. [probe] returns the fingerprint reported by the home address,
     * or null if it didn't answer within [PROBE_TIMEOUT_MS].
     */
    suspend fun decide(profile: ServerProfile, onUnmeteredWifi: Boolean, probe: suspend (String) -> String?): Boolean {
        if (!onUnmeteredWifi || !isEligible(profile)) return false
        val seen = probe(profile.localUrl!!) ?: return false
        return seen == profile.localFingerprint
    }

    fun setActive(profileId: String, localBase: String?) {
        _activeLocal.value = _activeLocal.value.toMutableMap().apply {
            if (localBase == null) remove(profileId) else put(profileId, localBase)
        }
    }

    /** The base URL requests for [profile] should go to right now. */
    fun effectiveBaseUrl(profile: ServerProfile): String =
        _activeLocal.value[profile.id]?.takeIf { it == profile.localUrl } ?: profile.baseUrl

    internal fun clearForTests() {
        _activeLocal.value = emptyMap()
    }
}
