package org.hello.reader.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `restored copy is moved into place only on a fresh install`() {
        val files = tmp.newFolder("files"); val db = File(tmp.root, "databases/hello_local.db")
        LibraryBackup.stagingFile(files).apply { parentFile!!.mkdirs(); writeText("RESTORED") }
        assertTrue(LibraryBackup.applyRestoredCopy(files, db))
        assertEquals("RESTORED", db.readText())
        assertFalse("staging removed", LibraryBackup.stagingFile(files).exists())
    }

    @Test
    fun `an existing library is never overwritten, staging still cleaned`() {
        val files = tmp.newFolder("files2"); val db = File(tmp.root, "db2/hello_local.db").apply { parentFile!!.mkdirs(); writeText("LIVE") }
        LibraryBackup.stagingFile(files).apply { parentFile!!.mkdirs(); writeText("OLD") }
        assertFalse(LibraryBackup.applyRestoredCopy(files, db))
        assertEquals("LIVE", db.readText())
        assertFalse(LibraryBackup.stagingFile(files).exists())
    }

    @Test
    fun `nothing staged means nothing happens`() {
        assertFalse(LibraryBackup.applyRestoredCopy(tmp.newFolder("f3"), File(tmp.root, "x.db")))
    }

    @Test
    fun `backup rules exclude the live database but not the opt-in copy`() {
        val dir = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
        for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val xml = File(dir, name).readText()
            for (f in listOf("hello_local.db", "hello_local.db-wal", "hello_local.db-shm")) {
                assertTrue("$name excludes $f", xml.contains("""domain="database" path="$f""""))
            }
            assertFalse("$name must not exclude the opt-in copy", xml.contains("library_backup"))
        }
    }
}
