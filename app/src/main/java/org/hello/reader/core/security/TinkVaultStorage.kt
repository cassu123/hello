package org.hello.reader.core.security

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import org.hello.reader.core.util.ReaderCacheUtils
import java.io.File

/**
 * SU10: the login vault on Google Tink (AES-256-GCM). The keyset is wrapped by a
 * non-exportable Android Keystore key, and the ciphertext is written atomically to
 * `filesDir/vault/profiles.enc`. Both the file and the keyset prefs are excluded from cloud
 * backup and device transfer (backup_rules.xml / data_extraction_rules.xml).
 */
class TinkVaultStorage private constructor(
    private val file: File,
    private val aead: Aead,
) : VaultStorage {

    override fun read(): String? {
        if (!file.isFile) return null
        val plain = aead.decrypt(file.readBytes(), ASSOCIATED_DATA) // throws GeneralSecurityException if tampered
        return String(plain, Charsets.UTF_8)
    }

    override fun write(value: String): Boolean = try {
        file.parentFile?.mkdirs()
        val cipher = aead.encrypt(value.toByteArray(Charsets.UTF_8), ASSOCIATED_DATA)
        ReaderCacheUtils.atomicWrite(file) { it.write(cipher) }
        true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    override fun exists(): Boolean = file.isFile

    override fun clear() {
        file.delete()
    }

    companion object {
        const val KEYSET_PREFS = "hello_vault_keyset"
        private const val KEYSET_NAME = "hello_vault_keyset"
        private const val MASTER_KEY_URI = "android-keystore://hello_vault_master_key"
        private val ASSOCIATED_DATA = "hello-vault-profiles-v1".toByteArray()

        fun file(context: Context): File = File(File(context.filesDir, "vault"), "profiles.enc")

        /**
         * Performs Keystore I/O: call off the main thread. If the Keystore key was lost (some OEM
         * lock-screen resets, or restoring onto a new phone), the keyset and ciphertext are
         * unrecoverable: both are wiped and the user signs in again instead of crash-looping.
         */
        fun open(context: Context): TinkVaultStorage {
            val app = context.applicationContext
            AeadConfig.register()
            val aead = try {
                buildAead(app)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                app.deleteSharedPreferences(KEYSET_PREFS)
                file(app).delete()
                buildAead(app)
            }
            return TinkVaultStorage(file(app), aead)
        }

        private fun buildAead(context: Context): Aead =
            AndroidKeysetManager.Builder()
                .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }
}
