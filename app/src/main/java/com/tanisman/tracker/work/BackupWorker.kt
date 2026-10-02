package com.tanisman.tracker.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.tanisman.tracker.data.backup.BackupManager
import com.tanisman.tracker.data.db.DatabaseKeyStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * The nightly archive.
 *
 * The passphrase is the database key, so the archive is exactly as protected as
 * the database it came from and the user is never asked for a second secret at
 * 03:30. Restoring onto a different device needs the key exported from
 * settings, which is a deliberate step rather than an oversight.
 */
@HiltWorker
class BackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val backups: BackupManager,
    private val keyStore: DatabaseKeyStore,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val key = keyStore.passphrase()
        val password = CharArray(key.size) { (key[it].toInt() and 0xFF).toChar() }
        key.fill(0)
        return backups.create(password).fold(
            onSuccess = { Result.success() },
            onFailure = { Result.retry() },
        )
    }

    companion object {
        const val NAME = "nightly-backup"
    }
}
