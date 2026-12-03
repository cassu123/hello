package org.hello.reader.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** E5: a real v7 database migrates to v8 without losing books or ratings. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val dbName = "migration-test"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), HelloDatabase::class.java)

    @Test
    fun migrate7To8KeepsBooksAndRatingsAndAddsCleanFlag() {
        helper.createDatabase(dbName, 7).apply {
            execSQL(
                "INSERT INTO books (id, server_id, user_id, title, authors, narrators, media_type, duration_seconds, " +
                    "total_chapters, download_status, download_progress, tags, created_at, rating) VALUES " +
                    "('b1', 's1', 'u1', 'Frankenstein', 'Mary Shelley', '', 'READALOUD', 0, 1, 'NOT_DOWNLOADED', 0, '', 0, 4.5)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(dbName, 8, true, HelloDatabase.MIGRATION_7_8)
        db.query("SELECT title, rating, rating_dirty FROM books WHERE id = 'b1'").use { c ->
            c.moveToFirst()
            assertEquals("Frankenstein", c.getString(0))
            assertEquals(4.5, c.getDouble(1), 0.0001)
            assertEquals("existing ratings start as synced", 0, c.getInt(2))
        }
    }
}
