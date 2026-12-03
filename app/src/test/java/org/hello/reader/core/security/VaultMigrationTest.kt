package org.hello.reader.core.security

import org.hello.reader.core.security.VaultMigration.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VaultMigrationTest {

    /** In-memory new store; can simulate write failure, corrupt data, and a crash after writing. */
    private class FakeStore(var data: String? = null) : VaultStorage {
        var failWrite = false
        var corrupt = false
        var crashAfterWrite = false
        override fun read(): String? {
            if (corrupt && data != null) throw java.security.GeneralSecurityException("bad tag")
            return data
        }
        override fun write(value: String): Boolean {
            if (failWrite) return false
            data = value
            if (crashAfterWrite) throw IllegalStateException("process died after write")
            return true
        }
        override fun exists() = data != null
        override fun clear() { data = null; corrupt = false }
    }

    private class Old(var value: String?, var present: Boolean = value != null) {
        var unreadable = false
        fun exists() = present
        fun read(): String? = if (unreadable) throw java.io.IOException("keystore lost") else value
        fun delete() { present = false; value = null }
    }

    private fun run(store: FakeStore, old: Old) =
        VaultMigration.migrate(store, old::exists, old::read, old::delete)

    private val json = """[{"id":"p1","authToken":"T"}]"""

    @Test
    fun `fresh install has nothing to do`() {
        assertEquals(Outcome.NOTHING_TO_DO, run(FakeStore(), Old(null)).outcome)
    }

    @Test
    fun `migrates, verifies and deletes the old store, then is idempotent`() {
        val store = FakeStore(); val old = Old(json)
        val r = run(store, old)
        assertEquals(Outcome.MIGRATED, r.outcome)
        assertFalse(r.useOld)
        assertEquals(json, store.data)
        assertFalse("old store deleted", old.exists())
        assertEquals(Outcome.ALREADY_MIGRATED, run(store, old).outcome)
        assertEquals(json, store.data)
    }

    @Test
    fun `crash right after writing the new store converges on next launch`() {
        val store = FakeStore().apply { crashAfterWrite = true }; val old = Old(json)
        runCatching { run(store, old) } // "process dies"
        assertTrue("old still present after crash", old.exists())
        store.crashAfterWrite = false
        assertEquals(Outcome.ALREADY_MIGRATED, run(store, old).outcome)
        assertFalse("old deleted on the next launch", old.exists())
        assertEquals(json, store.data)
    }

    @Test
    fun `write failure keeps the old store working this session and retries later`() {
        val store = FakeStore().apply { failWrite = true }; val old = Old(json)
        val r = run(store, old)
        assertEquals(Outcome.KEPT_OLD_THIS_SESSION, r.outcome)
        assertTrue(r.useOld)
        assertTrue(old.exists())
        store.failWrite = false
        assertEquals(Outcome.MIGRATED, run(store, old).outcome)
    }

    @Test
    fun `undecryptable new store is cleared and migrated again from old`() {
        val store = FakeStore("garbage").apply { corrupt = true }; val old = Old(json)
        assertEquals(Outcome.MIGRATED, run(store, old).outcome)
        assertEquals(json, store.data)
    }

    @Test
    fun `unreadable old store is deleted and the user signs in again`() {
        val store = FakeStore(); val old = Old(json).apply { unreadable = true }
        val r = run(store, old)
        assertEquals(Outcome.OLD_UNREADABLE_RESET, r.outcome)
        assertFalse(old.exists())
        assertNull(store.data)
    }

    @Test
    fun `backup and device-transfer rules exclude the new vault files`() {
        val dir = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
        for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val xml = File(dir, name).readText()
            assertTrue("$name excludes vault/", xml.contains("""domain="file" path="vault/""""))
            assertTrue("$name excludes keyset", xml.contains("""path="hello_vault_keyset.xml""""))
        }
        val extraction = File(dir, "data_extraction_rules.xml").readText()
        assertEquals("both cloud-backup and device-transfer", 2, Regex("""path="vault/"""").findAll(extraction).count())
    }
}
