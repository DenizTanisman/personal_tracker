package com.tanisman.tracker.data.assistant

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.search.Fts
import java.io.File
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * The assistant index (ÜR-03).
 *
 * Separate from `tracker.db` on purpose, and the separation is the whole idea:
 *
 * * `tracker.db` is the projection of **your** decisions. It is rebuilt from an
 *   append-only log that is the only copy of what you wrote, and it is backed
 *   up.
 * * `assistant.db` is a cache of **the world's** data — mail, messages, files.
 *   Every row of it exists somewhere else as well, in the raw store beside it
 *   and in the app it came from. It is never backed up, and deleting it costs
 *   a rebuild and nothing more.
 *
 * Mixing the two would mean either backing up a copy of the mailbox or risking
 * the ledger every time an indexing bug needed a clean slate.
 */
@Database(
    entities = [
        DocumentEntity::class,
        SyncStateEntity::class,
        JobEntity::class,
    ],
    version = AssistantDatabase.SCHEMA_VERSION,
    exportSchema = false,
)
abstract class AssistantDatabase : RoomDatabase() {

    abstract fun documents(): DocumentDao
    abstract fun syncState(): SyncStateDao
    abstract fun jobs(): JobDao

    companion object {
        const val SCHEMA_VERSION = 1
        const val DB_NAME = "assistant.db"

        /**
         * Open the index, encrypted, or rebuild it.
         *
         * The same refusal as the tracker database: no plaintext path. What is
         * different is the recovery — here *any* failure to open is recoverable
         * by deleting the file, because nothing in it is the only copy.
         */
        fun open(context: Context, keyStore: DatabaseKeyStore): AssistantDatabase {
            System.loadLibrary("sqlcipher")
            return try {
                build(context, keyStore).also { it.openHelper.writableDatabase }
            } catch (t: Throwable) {
                if (t is DatabaseKeyStore.UnavailableException) throw t
                context.deleteDatabase(DB_NAME)
                build(context, keyStore).also { it.openHelper.writableDatabase }
            }
        }

        private fun build(context: Context, keyStore: DatabaseKeyStore): AssistantDatabase {
            val passphrase = keyStore.keyFor(DatabaseKeyStore.ASSISTANT_DB)
            return Room.databaseBuilder(context, AssistantDatabase::class.java, DB_NAME)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .fallbackToDestructiveMigration()
                .addCallback(Callbacks)
                .build()
        }

        fun file(context: Context): File = context.getDatabasePath(DB_NAME)
    }

    /**
     * The full-text index Room cannot declare (ÜR-04).
     *
     * Room's FTS support stops at FTS4, and the tokenizer this needs —
     * `trigram`, which matches inside words and so handles Turkish suffixes
     * without a stemmer — is FTS5. So the table and its triggers are written
     * here as SQL, next to the constraints, and re-applied on every open for
     * the same reason those are: a rule created once at install time is frozen
     * at whatever it said then.
     */
    private object Callbacks : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = Fts.applyDocumentIndex(db)

        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys = ON")
            Fts.applyDocumentIndex(db)
        }
    }
}
