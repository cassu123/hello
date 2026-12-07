package org.hello.reader.feature.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.hello.reader.core.network.InsecureHttpConsent
import org.hello.reader.core.network.NetworkPolicy
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.hello.reader.app.appContainer
import org.hello.reader.core.data.ReaderPreferencesRepository
import org.hello.reader.core.database.dao.BookDao
import org.hello.reader.core.model.PlaybackSkipLengths
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReaderThemePreset
import org.hello.reader.core.model.ServerProfile
import org.hello.reader.core.security.SecurityVault
import org.hello.reader.feature.library.BookImportController
import org.hello.reader.feature.library.ImportEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class SettingsViewModel(
    private val vault: SecurityVault,
    private val imports: BookImportController<Uri>,
    bookDao: BookDao,
    private val preferencesRepository: ReaderPreferencesRepository? = null,
    /** SU9: status check of a candidate home address; returns its fingerprint or null. */
    private val probeHomeAddress: suspend (String) -> String? = { null },
) : ViewModel() {

    val activeProfile: StateFlow<ServerProfile?> = vault.activeProfile
    val profiles: StateFlow<List<ServerProfile>> = vault.profiles

    val localBooksCount: StateFlow<Int> = bookDao.observeLocalBooks()
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val readerSettings: StateFlow<ReaderSettings> = preferencesRepository?.settings
        ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReaderSettings())
        ?: MutableStateFlow(ReaderSettings()).asStateFlow()

    /** The stored settings, waiting for the first read instead of returning the placeholder default. */
    suspend fun loadSettings(): ReaderSettings = preferencesRepository?.settings?.first() ?: ReaderSettings()

    /** Saves the custom theme and makes it the active one. */
    fun saveCustomTheme(name: String, isNight: Boolean, backgroundHex: String, foregroundHex: String, highlightHex: String) {
        updateSettings {
            it.copy(
                themePreset = ReaderThemePreset.CUSTOM,
                customThemeName = name.trim().ifBlank { "Custom" },
                customIsNight = isNight,
                customBackgroundHex = backgroundHex.normalizedHex(),
                customForegroundHex = foregroundHex.normalizedHex(),
                customHighlightHex = highlightHex.normalizedHex(),
                selectedLightTheme = if (!isNight) "CUSTOM" else it.selectedLightTheme,
                selectedDarkTheme = if (isNight) "CUSTOM" else it.selectedDarkTheme,
                darkModePreference = if (isNight) org.hello.reader.core.model.DarkModePreference.DARK else org.hello.reader.core.model.DarkModePreference.LIGHT,
            )
        }
    }

    fun selectLightTheme(key: String) {
        updateSettings { current ->
            val preset = org.hello.reader.core.model.ReaderThemePreset.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
            val isShowingLight = when (current.darkModePreference) {
                org.hello.reader.core.model.DarkModePreference.LIGHT -> true
                org.hello.reader.core.model.DarkModePreference.DARK -> false
                org.hello.reader.core.model.DarkModePreference.DEVICE -> !current.isNightTheme
            }
            current.copy(
                selectedLightTheme = key,
                themePreset = if (isShowingLight && preset != null) preset else current.themePreset,
            )
        }
    }

    fun selectDarkTheme(key: String) {
        updateSettings { current ->
            val preset = org.hello.reader.core.model.ReaderThemePreset.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
            val isShowingDark = when (current.darkModePreference) {
                org.hello.reader.core.model.DarkModePreference.LIGHT -> false
                org.hello.reader.core.model.DarkModePreference.DARK -> true
                org.hello.reader.core.model.DarkModePreference.DEVICE -> current.isNightTheme
            }
            current.copy(
                selectedDarkTheme = key,
                themePreset = if (isShowingDark && preset != null) preset else current.themePreset,
            )
        }
    }

    /** Steps narration speed by [delta], kept within the player's 0.5x–3.5x range. */
    fun stepPlaybackSpeed(delta: Float) {
        updateSettings {
            val next = ((it.playbackSpeed + delta) * 100).roundToInt() / 100f
            it.copy(playbackSpeed = next.coerceIn(MIN_SPEED, MAX_SPEED))
        }
    }

    /** Steps skip-back duration by [delta] seconds, clamped to 5–120 s. */
    fun stepSkipBack(delta: Int) {
        updateSettings { it.copy(skipBackSeconds = stepSkipSeconds(it.skipBackSeconds, delta)) }
    }

    /** Steps skip-forward duration by [delta] seconds, clamped to 5–120 s. */
    fun stepSkipForward(delta: Int) {
        updateSettings { it.copy(skipForwardSeconds = stepSkipSeconds(it.skipForwardSeconds, delta)) }
    }

    private fun stepSkipSeconds(current: Int, delta: Int): Int =
        PlaybackSkipLengths.clamp(PlaybackSkipLengths.clamp(current) + delta)

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        val repo = preferencesRepository ?: return
        viewModelScope.launch {
            repo.updateSettings(transform)
        }
    }

    /** Imports run app-wide, so they survive leaving Settings mid-copy. */
    val importsInProgress: StateFlow<Int> = imports.inProgress
    val importEvents: SharedFlow<ImportEvent> = imports.events

    fun selectProfile(id: String) {
        viewModelScope.launch {
            vault.setActiveProfile(id)
        }
    }

    /** SU8: true if [profile] is plain http to a public address (needs the user's consent). */
    fun needsInsecureConsent(profile: ServerProfile): Boolean =
        profile.baseUrl.toHttpUrlOrNull()?.let(NetworkPolicy::requiresConsent) == true

    fun isInsecureConsented(profile: ServerProfile): Boolean =
        InsecureHttpConsent.profileConsented(profile, currentMajor)

    /** SU8: give or withdraw consent. Withdrawn = Hello sends nothing to this server. */
    fun setInsecureConsent(profile: ServerProfile, allowed: Boolean) {
        viewModelScope.launch {
            vault.saveProfile(profile.copy(insecureHttpAckMajor = if (allowed) currentMajor else null))
        }
    }

    private val currentMajor: Int = InsecureHttpConsent.majorVersion(org.hello.reader.BuildConfig.VERSION_NAME)

    /** SU9 result of trying to save a home-network address. */
    enum class HomeAddressResult { SAVED, INVALID, NOT_HOME_NETWORK, NEEDS_RISK_ACCEPTANCE, UNREACHABLE }

    /** Pure validation (unit-tested): normalized home address, or the reason it's refused. */
    fun validateHomeAddress(input: String, riskAccepted: Boolean): Pair<String?, HomeAddressResult?> {
        val base = (org.hello.reader.core.network.ServerUrl.normalize(input) as? org.hello.reader.core.network.ServerUrl.Result.Valid)?.baseUrl
            ?: return null to HomeAddressResult.INVALID
        val url = base.toHttpUrlOrNull() ?: return null to HomeAddressResult.INVALID
        if (!NetworkPolicy.isLocalHost(url.host)) return null to HomeAddressResult.NOT_HOME_NETWORK
        if (!url.isHttps && !riskAccepted) return null to HomeAddressResult.NEEDS_RISK_ACCEPTANCE
        return base to null
    }

    suspend fun saveHomeAddress(profile: ServerProfile, input: String, riskAccepted: Boolean): HomeAddressResult {
        val (base, refusal) = validateHomeAddress(input, riskAccepted)
        if (refusal != null || base == null) return refusal ?: HomeAddressResult.INVALID
        val fingerprint = probeHomeAddress(base) ?: return HomeAddressResult.UNREACHABLE
        vault.saveProfile(
            profile.copy(
                localUrl = base,
                localFingerprint = fingerprint,
                localHttpRiskAccepted = !base.startsWith("https://") && riskAccepted,
            ),
        )
        return HomeAddressResult.SAVED
    }

    fun removeHomeAddress(profile: ServerProfile) {
        viewModelScope.launch {
            vault.saveProfile(profile.copy(localUrl = null, localFingerprint = null, localHttpRiskAccepted = false))
            org.hello.reader.core.network.LocalRoute.setActive(profile.id, null)
        }
    }

    fun disconnectProfile() {
        viewModelScope.launch {
            vault.clearActiveProfile()
        }
    }

    fun importBook(uri: Uri) = imports.import(uri)

    companion object {
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3.5f
        const val MIN_SKIP_SECONDS = PlaybackSkipLengths.MIN_SECONDS
        const val MAX_SKIP_SECONDS = PlaybackSkipLengths.MAX_SECONDS
        const val SKIP_STEP_SECONDS = PlaybackSkipLengths.STEP_SECONDS

        val Factory = viewModelFactory {
            initializer {
                val container = appContainer
                SettingsViewModel(
                    vault = container.vault,
                    imports = container.bookImports,
                    preferencesRepository = container.readerPreferencesRepository,
                    bookDao = container.database.bookDao(),
                    probeHomeAddress = { url ->
                        kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                            (container.serverConnectionRepository.checkHealth(url) as? org.hello.reader.core.data.ConnectionResult.Success)
                                ?.value?.let(org.hello.reader.core.network.LocalRoute::fingerprint)
                        }
                    },
                )
            }
        }
    }
}

/** "fafaf2" / " #FAFAF2 " -> "#FAFAF2". */
internal fun String.normalizedHex(): String = "#" + trim().removePrefix("#").uppercase(Locale.ROOT)
