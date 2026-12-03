package org.hello.reader.core.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** SU10 on a real device: old EncryptedSharedPreferences → Tink vault, with the real Keystore. */
@RunWith(AndroidJUnit4::class)
class VaultMigrationDeviceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val oldFile get() = File(context.filesDir.parentFile, "shared_prefs/${EncryptedProfileStore.PREFS_NAME}.xml")

    private fun wipe() {
        context.deleteSharedPreferences(EncryptedProfileStore.PREFS_NAME)
        context.deleteSharedPreferences(TinkVaultStorage.KEYSET_PREFS)
        TinkVaultStorage.file(context).delete()
    }

    @Before fun before() = wipe()
    @After fun after() = wipe()

    @Test
    fun migratesRealOldStoreToTinkAndDeletesIt() {
        val json = """[{"id":"p1","name":"Home","baseUrl":"https://reader.example.com","authToken":"SECRET-TOKEN","userId":"u","username":"x","isActive":true}]"""
        PrefsVaultStorage(EncryptedProfileStore.open(context)).write(json)
        assertTrue("old store exists before migration", oldFile.isFile)

        val storage = VaultMigration.openStorage(context)
        assertTrue(storage is TinkVaultStorage)
        assertEquals(json, storage.read())
        assertFalse("old store deleted", oldFile.isFile)

        val ciphertext = TinkVaultStorage.file(context).readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("token is not stored in plain text", ciphertext.contains("SECRET-TOKEN"))

        // Second launch: already migrated, same data.
        assertEquals(json, VaultMigration.openStorage(context).read())
    }

    @Test
    fun vaultRoundTripsThroughTinkStorage() {
        val storage = VaultMigration.openStorage(context)
        assertTrue(storage.write("hello"))
        assertEquals("hello", TinkVaultStorage.open(context).read())
    }
}
