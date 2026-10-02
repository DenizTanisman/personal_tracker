package com.tanisman.tracker

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import java.io.RandomAccessFile
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The encryption self-check behind the M0 `TEST DURAGI`.
 *
 * Two things have to hold on a real device: the file on disk is not a readable
 * SQLite database, and there is no code path that opens a plaintext one.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseEncryptionTest {

    @Test
    fun the_database_file_is_not_plaintext_sqlite() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = TrackerDatabase.open(context, DatabaseKeyStore(context))
        // Force the file into existence.
        db.openHelper.writableDatabase
        db.close()

        val file = TrackerDatabase.file(context)
        assertThat(file.exists()).isTrue()

        val header = ByteArray(16)
        RandomAccessFile(file, "r").use { it.readFully(header) }
        val asText = String(header, Charsets.US_ASCII)
        // A plaintext SQLite file starts with this exact string. SQLCipher
        // encrypts from the first byte, so it must not appear.
        assertThat(asText).doesNotContain("SQLite format 3")
    }

    @Test
    fun the_key_is_stable_across_calls() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = DatabaseKeyStore(context)
        val first = store.passphrase()
        val second = store.passphrase()
        assertThat(first).isEqualTo(second)
        assertThat(first).hasLength(32)
        assertThat(store.hasKey()).isTrue()
    }
}
