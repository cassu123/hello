package org.hello.reader.core.security

import android.content.Context
import org.hello.reader.core.util.AppLog

/**
 * SU10: one-time move from the retired `security-crypto` store to [TinkVaultStorage].
 *
 * Read old → write new → read back and compare → delete old. No period with two live copies:
 * the old store is deleted as soon as the new one is verified. Crash-safe and idempotent, so
 * re-running after a crash at ANY step converges:
 * - crash before the write: old intact, the next launch migrates again;
 * - crash after the write: the new store exists and decrypts, so the next launch just deletes old;
 * - the new store exists but can't be decrypted: it's cleared and migrated again from old.
 * If the old store can't be read at all, it's deleted and the user signs in again.
 * If the new store can't be written or verified, the old store keeps working this session.
 */
object VaultMigration {

    enum class Outcome { NOTHING_TO_DO, ALREADY_MIGRATED, MIGRATED, OLD_UNREADABLE_RESET, KEPT_OLD_THIS_SESSION }

    data class Result(val outcome: Outcome, val useOld: Boolean)

    fun migrate(
        newStore: VaultStorage,
        oldExists: () -> Boolean,
        readOld: () -> String?,
        deleteOld: () -> Unit,
    ): Result {
        if (newStore.exists()) {
            val readable = runCatching { newStore.read() }.isSuccess
            if (readable) {
                if (oldExists()) deleteOld()
                return Result(Outcome.ALREADY_MIGRATED, useOld = false)
            }
            newStore.clear() // corrupt or undecryptable: start over from the old store
        }
        if (!oldExists()) return Result(Outcome.NOTHING_TO_DO, useOld = false)

        val old = runCatching { readOld() }.getOrNull()
        if (old == null) {
            runCatching { deleteOld() }
            return Result(Outcome.OLD_UNREADABLE_RESET, useOld = false)
        }
        if (!newStore.write(old)) return Result(Outcome.KEPT_OLD_THIS_SESSION, useOld = true)
        val back = runCatching { newStore.read() }.getOrNull()
        if (back != old) {
            newStore.clear()
            return Result(Outcome.KEPT_OLD_THIS_SESSION, useOld = true)
        }
        deleteOld()
        return Result(Outcome.MIGRATED, useOld = false)
    }

    /** Production: opens the vault storage, migrating first if needed. Call off the main thread. */
    fun openStorage(context: Context): VaultStorage {
        val app = context.applicationContext
        val newStore = TinkVaultStorage.open(app)
        val oldFile = java.io.File(app.filesDir.parentFile, "shared_prefs/${EncryptedProfileStore.PREFS_NAME}.xml")
        val oldPrefs by lazy { EncryptedProfileStore.open(app) }
        val result = migrate(
            newStore = newStore,
            oldExists = { oldFile.isFile },
            readOld = { PrefsVaultStorage(oldPrefs).read() },
            deleteOld = { app.deleteSharedPreferences(EncryptedProfileStore.PREFS_NAME) },
        )
        if (result.outcome != Outcome.NOTHING_TO_DO && result.outcome != Outcome.ALREADY_MIGRATED) {
            AppLog.w("VaultMigration", "Vault migration: ${result.outcome}")
        }
        return if (result.useOld) PrefsVaultStorage(oldPrefs) else newStore
    }
}
