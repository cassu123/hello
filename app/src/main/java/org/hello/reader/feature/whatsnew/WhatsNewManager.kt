package org.hello.reader.feature.whatsnew

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import org.hello.reader.BuildConfig

/**
 * Pure decision function determining whether the automatic What's New bottom sheet
 * should be displayed to the user.
 *
 * @param currentCode The app's current versionCode (e.g. [BuildConfig.VERSION_CODE]).
 * @param lastSeenCode The last versionCode for which the user dismissed the What's New sheet,
 *                     or null if no version has been recorded yet.
 * @param isFreshInstall Whether this is a brand new install rather than an upgrade.
 * @param hasNotes Whether there are release notes available for [currentCode].
 */
fun shouldShowWhatsNew(
    currentCode: Int,
    lastSeenCode: Int?,
    isFreshInstall: Boolean,
    hasNotes: Boolean,
): Boolean {
    if (!hasNotes) return false
    if (isFreshInstall) return false
    if (lastSeenCode == null) return true // Upgrade from an older version that didn't track lastSeenCode
    return currentCode > lastSeenCode
}

/**
 * Persistence abstraction for storing and retrieving the last-seen What's New version code.
 */
interface WhatsNewStorage {
    fun getLastSeenVersionCode(): Int?
    fun setLastSeenVersionCode(versionCode: Int)
}

/**
 * SharedPreferences-backed implementation of [WhatsNewStorage].
 */
class SharedPreferencesWhatsNewStorage(
    private val prefs: SharedPreferences,
) : WhatsNewStorage {

    override fun getLastSeenVersionCode(): Int? {
        return if (prefs.contains(KEY_LAST_SEEN_VERSION_CODE)) {
            prefs.getInt(KEY_LAST_SEEN_VERSION_CODE, -1)
        } else {
            null
        }
    }

    override fun setLastSeenVersionCode(versionCode: Int) {
        prefs.edit { putInt(KEY_LAST_SEEN_VERSION_CODE, versionCode) }
    }

    companion object {
        const val PREFS_NAME = "hello_whats_new"
        const val KEY_LAST_SEEN_VERSION_CODE = "last_seen_version_code"

        fun create(context: Context): SharedPreferencesWhatsNewStorage {
            return SharedPreferencesWhatsNewStorage(
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            )
        }
    }
}

/**
 * Checks whether the app installation is a fresh install by inspecting [PackageInfo.firstInstallTime]
 * and [PackageInfo.lastUpdateTime].
 */
fun isPackageFreshInstall(context: Context): Boolean {
    return runCatching {
        val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        packageInfo.firstInstallTime == packageInfo.lastUpdateTime
    }.getOrDefault(false)
}

/**
 * Coordinates checking and dismissing the What's New sheet.
 */
class WhatsNewController(
    private val storage: WhatsNewStorage,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val isFreshInstallProvider: () -> Boolean,
) {

    /**
     * Evaluates whether the automatic What's New sheet should be shown.
     * On a fresh install, silently records the current code and returns false.
     */
    fun shouldShowAutoSheet(): Boolean {
        val lastSeen = storage.getLastSeenVersionCode()
        val hasNotes = WhatsNewRepository.getNotesForVersion(currentVersionCode) != null

        val isFresh = if (lastSeen == null) isFreshInstallProvider() else false
        if (isFresh && lastSeen == null) {
            // Fresh install: record silently and do not show
            storage.setLastSeenVersionCode(currentVersionCode)
            return false
        }

        return shouldShowWhatsNew(
            currentCode = currentVersionCode,
            lastSeenCode = lastSeen,
            isFreshInstall = isFresh,
            hasNotes = hasNotes,
        )
    }

    /**
     * Called when the automatic sheet is dismissed (via button, swipe, or back).
     * Saves the current version code if notes exist for this version.
     */
    fun onAutoSheetDismissed() {
        val hasNotes = WhatsNewRepository.getNotesForVersion(currentVersionCode) != null
        if (hasNotes) {
            storage.setLastSeenVersionCode(currentVersionCode)
        }
    }

    companion object {
        fun create(context: Context): WhatsNewController {
            return WhatsNewController(
                storage = SharedPreferencesWhatsNewStorage.create(context),
                currentVersionCode = BuildConfig.VERSION_CODE,
                isFreshInstallProvider = { isPackageFreshInstall(context) },
            )
        }
    }
}
