package org.hello.reader.core.security

import android.annotation.SuppressLint
import android.content.SharedPreferences
import androidx.core.content.edit

/** Where [SecurityVaultImpl] keeps its single serialized profile list. */
interface VaultStorage {
    /** The stored text, or null if nothing is stored. Throws if it exists but can't be decrypted. */
    fun read(): String?

    /** Durably stores [value]. Returns false if it couldn't be written. */
    fun write(value: String): Boolean

    fun exists(): Boolean

    fun clear()
}

/** Adapter for the legacy/test SharedPreferences backing. */
class PrefsVaultStorage(private val prefs: SharedPreferences) : VaultStorage {
    override fun read(): String? = prefs.getString(KEY_PROFILES, null)
    // commit() (not apply/KTX edit) on purpose: the vault must know the write reached disk.
    @SuppressLint("ApplySharedPref", "UseKtx")
    override fun write(value: String): Boolean = prefs.edit().putString(KEY_PROFILES, value).commit()
    override fun exists(): Boolean = prefs.contains(KEY_PROFILES)
    override fun clear() {
        prefs.edit(commit = true) { remove(KEY_PROFILES) }
    }

    companion object {
        const val KEY_PROFILES = "vault_server_profiles"
    }
}
