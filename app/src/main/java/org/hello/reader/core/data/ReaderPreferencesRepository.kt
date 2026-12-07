package org.hello.reader.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import org.hello.reader.core.model.PlaybackSkipLengths
import org.hello.reader.core.model.PreferredReaderMode
import org.hello.reader.core.model.ReaderSettings
import org.hello.reader.core.model.ReaderThemePreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.hello.reader.core.util.AppLog

private val Context.readerPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "hello_reader_preferences",
)

/**
 * Persists typographic, visual theme, and audio customization settings in Jetpack DataStore.
 */
class ReaderPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.readerPreferencesDataStore)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    internal fun decodeSettings(raw: String): ReaderSettings {
        val decoded = json.decodeFromString(ReaderSettings.serializer(), raw)
        val existingIds = decoded.readingProfiles.map { it.id }.toSet()
        val missingDefaults = org.hello.reader.core.model.DefaultReadingProfiles.filter { it.id !in existingIds }
        val withProfiles = if (missingDefaults.isEmpty()) {
            decoded
        } else {
            decoded.copy(readingProfiles = decoded.readingProfiles + missingDefaults)
        }
        val root = runCatching { Json.parseToJsonElement(raw).jsonObject }
            .onFailure { AppLog.w("ReaderPreferences", "Saved settings aren't a JSON object", it) }
            .getOrNull() ?: return withProfiles

        val hasLightKey = root.containsKey("selectedLightTheme")
        val hasDarkKey = root.containsKey("selectedDarkTheme")
        if (hasLightKey && hasDarkKey) return withProfiles

        val preset = withProfiles.themePreset
        val isNight = if (preset == ReaderThemePreset.CUSTOM) {
            withProfiles.customIsNight
        } else {
            preset.isNight
        }
        val themeKey = if (preset == ReaderThemePreset.CUSTOM) {
            "CUSTOM"
        } else {
            preset.name
        }

        return withProfiles.copy(
            selectedLightTheme = if (!hasLightKey && !isNight) themeKey else withProfiles.selectedLightTheme,
            selectedDarkTheme = if (!hasDarkKey && isNight) themeKey else withProfiles.selectedDarkTheme,
        )
    }

    val settings: Flow<ReaderSettings> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_SETTINGS_JSON] ?: return@map ReaderSettings()
        try {
            decodeSettings(raw)
        } catch (e: SerializationException) {
            ReaderSettings()
        }
    }

    internal val playbackSkipLengths: Flow<PlaybackSkipLengths> =
        settings.map(PlaybackSkipLengths::from).distinctUntilChanged()

    suspend fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_SETTINGS_JSON]?.let {
                runCatching { decodeSettings(it) }.getOrNull()
            } ?: ReaderSettings()
            val transformed = transform(current)
            val updated = transformed.copy(
                fontScalePercent = transformed.fontScalePercent.coerceIn(80, 250),
                lineHeightMultiplier = transformed.lineHeightMultiplier.coerceIn(1.0f, 2.5f),
                letterSpacingEm = transformed.letterSpacingEm.coerceIn(-0.05f, 0.25f),
                paragraphSpacingEm = transformed.paragraphSpacingEm.coerceIn(0.0f, 2.0f),
                boldWeight = transformed.boldWeight.coerceIn(0, 3),
            )
            prefs[KEY_SETTINGS_JSON] = json.encodeToString(ReaderSettings.serializer(), updated)
        }
    }

    /** Learned silent reading speed, kept out of [ReaderSettings] because it changes as you read. */
    val readingWordsPerMinute: Flow<Float?> = dataStore.data.map { it[KEY_READING_WPM] }

    suspend fun saveReadingWordsPerMinute(wordsPerMinute: Float) {
        dataStore.edit { it[KEY_READING_WPM] = wordsPerMinute }
    }

    val homeShelvesJson: Flow<String?> = homeShelvesJson(null)

    fun homeShelvesJson(profileKey: String?): Flow<String?> = dataStore.data.map { prefs ->
        val key = if (profileKey.isNullOrBlank()) KEY_HOME_SHELVES_JSON else stringPreferencesKey("home_shelves_${profileKey}")
        prefs[key] ?: prefs[KEY_HOME_SHELVES_JSON]
    }

    suspend fun saveHomeShelvesJson(rawJson: String, profileKey: String? = null) {
        val key = if (profileKey.isNullOrBlank()) KEY_HOME_SHELVES_JSON else stringPreferencesKey("home_shelves_${profileKey}")
        dataStore.edit { prefs ->
            prefs[key] = rawJson
        }
    }

    fun observeBookMode(bookId: String, serverId: String, userId: String): Flow<PreferredReaderMode?> {
        val key = bookModesKey(serverId, userId)
        return dataStore.data.map { decodeBookModes(it[key])[bookId] }
    }

    suspend fun getBookMode(bookId: String, serverId: String, userId: String): PreferredReaderMode? =
        observeBookMode(bookId, serverId, userId).first()

    suspend fun setBookMode(bookId: String, serverId: String, userId: String, mode: PreferredReaderMode) {
        val key = bookModesKey(serverId, userId)
        dataStore.edit { prefs ->
            val current = decodeBookModes(prefs[key])
            if (current[bookId] == mode) return@edit
            val updated = current.toMutableMap().apply { put(bookId, mode) }
            prefs[key] = json.encodeToString(BOOK_MODES_SERIALIZER, updated)
        }
    }

    private fun bookModesKey(serverId: String, userId: String) =
        stringPreferencesKey("book_reader_modes_${serverId.length}_${serverId}_$userId")

    private fun decodeBookModes(raw: String?): Map<String, PreferredReaderMode> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString(BOOK_MODES_SERIALIZER, raw)
        }.onFailure {
            AppLog.w("ReaderPreferences", "Saved book modes could not be decoded", it)
        }.getOrDefault(emptyMap())
    }

    private companion object {
        val BOOK_MODES_SERIALIZER = MapSerializer(String.serializer(), PreferredReaderMode.serializer())
        val KEY_SETTINGS_JSON = stringPreferencesKey("reader_settings_json")
        val KEY_READING_WPM = floatPreferencesKey("reading_words_per_minute")
        val KEY_HOME_SHELVES_JSON = stringPreferencesKey("home_shelves_json")
    }
}
