package org.hello.reader.core.backup

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor

/**
 * SU11: full backup still follows backup_rules.xml / data_extraction_rules.xml (vault and live
 * database excluded). Only when the user turned on "Include library in Google backup" is a
 * consistent copy of the database added (see [LibraryBackup]).
 */
class HelloBackupAgent : BackupAgent() {

    override fun onFullBackup(data: FullBackupDataOutput) {
        super.onFullBackup(data)
        if (!LibraryBackup.isEnabled(this)) return
        try {
            LibraryBackup.stageCopy(this)?.let { fullBackupFile(it, data) }
        } finally {
            LibraryBackup.clearStaging(filesDir)
        }
    }

    // Key/value backup is unused (full backup only).
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit
}
