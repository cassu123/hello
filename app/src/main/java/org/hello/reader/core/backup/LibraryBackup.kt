package org.hello.reader.core.backup

import android.app.backup.BackupManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.edit
import org.hello.reader.core.database.HelloDatabase
import org.hello.reader.core.util.AppLog
import java.io.File

/**
 * SU11: the library database is left out of Google backup by default (reading progress already
 * syncs to the Storyteller server). One app-wide opt-in switch includes it.
 *
 * Android won't restore a file that the backup rules exclude, so the live database stays excluded
 * and, when the user opts in, [HelloBackupAgent] backs up a consistent COPY at
 * `files/library_backup/hello_local.db`. On a fresh install that copy is restored, and
 * [applyRestoredCopy] moves it into place before Room opens the database.
 */
object LibraryBackup {
    private const val PREFS = "hello_backup_prefs"
    private const val KEY_INCLUDE_LIBRARY = "include_library_in_backup"
    private const val STAGING_DIR = "library_backup"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_INCLUDE_LIBRARY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_INCLUDE_LIBRARY, enabled) }
        BackupManager(context).dataChanged()
    }

    fun stagingFile(filesDir: File): File = File(File(filesDir, STAGING_DIR), HelloDatabase.DATABASE_NAME)

    /** Copies the live database (after a WAL checkpoint) to the staging path. Null if there's no database. */
    fun stageCopy(context: Context): File? {
        val db = context.getDatabasePath(HelloDatabase.DATABASE_NAME)
        if (!db.isFile) return null
        try {
            SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { c -> c.moveToFirst() }
            }
        } catch (e: Exception) {
            AppLog.w("LibraryBackup", "WAL checkpoint failed; backing up the main file as-is", e)
        }
        val target = stagingFile(context.filesDir)
        target.parentFile?.mkdirs()
        db.copyTo(target, overwrite = true)
        return target
    }

    fun clearStaging(filesDir: File) {
        stagingFile(filesDir).delete()
    }

    /**
     * After a restore: moves a restored copy into place, but only when there is no database yet
     * (a fresh install). Never overwrites an existing library. Call before Room opens the DB.
     */
    fun applyRestoredCopy(filesDir: File, databaseFile: File): Boolean {
        val staged = stagingFile(filesDir)
        if (!staged.isFile) return false
        val applied = if (!databaseFile.exists() && staged.length() > 0) {
            databaseFile.parentFile?.mkdirs()
            staged.copyTo(databaseFile, overwrite = false)
            true
        } else {
            false
        }
        staged.delete()
        return applied
    }
}
