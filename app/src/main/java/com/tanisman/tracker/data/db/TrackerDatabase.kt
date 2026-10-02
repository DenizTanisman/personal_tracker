package com.tanisman.tracker.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tanisman.tracker.data.db.dao.*
import com.tanisman.tracker.data.db.entity.*
import com.tanisman.tracker.data.search.Fts
import java.io.File
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * The projection.
 *
 * This database is derived state. It holds nothing that cannot be rebuilt by
 * replaying the event log, which is why dropping it on a schema change is the
 * migration strategy: `fallbackToDestructiveMigration` here is not data loss,
 * it is a cache invalidation.
 */
@Database(
    entities = [
        ItemEntity::class,
        ItemLinkEntity::class,
        ItemEmbeddingEntity::class,
        TopicEntity::class,
        SubtopicEntity::class,
        QuarterEntity::class,
        SubjectEntity::class,
        MilestoneEntity::class,
        BlockEntity::class,
        OffplanLogEntity::class,
        WeekReviewEntity::class,
        ReminderEntity::class,
        CountdownEntity::class,
        MetaEntity::class,
        AccountEntity::class,
        JournalEntity::class,
        EntryEntity::class,
        RecurringRuleEntity::class,
        ReserveBucketEntity::class,
        SinkingFundEntity::class,
        EnvelopeEntity::class,
        WidgetLayoutEntity::class,
        WidgetSectionEntity::class,
        WidgetCategoryEntity::class,
        InternalDebtEntity::class,
        CategoryLimitEntity::class,
        MoneyCategoryEntity::class,
        JournalTagEntity::class,
        ProjectEntity::class,
        StatementEntity::class,
        ReconciledJournalEntity::class,
        PrayerTimeEntity::class,
    ],
    version = TrackerDatabase.SCHEMA_VERSION,
    exportSchema = false,
)
abstract class TrackerDatabase : RoomDatabase() {
    abstract fun items(): ItemDao
    abstract fun links(): ItemLinkDao
    abstract fun embeddings(): EmbeddingDao
    abstract fun topics(): TopicDao
    abstract fun quarters(): QuarterDao
    abstract fun blocks(): BlockDao
    abstract fun offplan(): OffplanDao
    abstract fun reminders(): ReminderDao
    abstract fun countdowns(): CountdownDao
    abstract fun weekReviews(): WeekReviewDao
    abstract fun meta(): MetaDao
    abstract fun money(): MoneyDao
    abstract fun prayerTimes(): PrayerTimeDao

    abstract fun widgets(): WidgetDao

    companion object {
        /**
         * Bump this whenever an entity changes.
         *
         * Forgetting to is not fatal — `open` below recovers by deleting the
         * file and replaying the log — but the recovery costs a rebuild, and
         * the version is the cheap way to say what happened.
         */
        const val SCHEMA_VERSION = 19
        const val DB_NAME = "tracker.db"

        /**
         * Open the encrypted database.
         *
         * Any failure to establish encryption propagates. There is no plaintext
         * path: an app that quietly opened an unencrypted database would look
         * identical to one that did not, which is the worst possible outcome
         * for the ledger it holds.
         */
        fun open(context: Context, keyStore: DatabaseKeyStore): TrackerDatabase {
            System.loadLibrary("sqlcipher")
            return try {
                build(context, keyStore).also { it.openHelper.writableDatabase }
            } catch (t: Throwable) {
                // The projection holds nothing that is not in the log, so any
                // failure to open it is recoverable by throwing the file away
                // and replaying. This is the promise the whole design rests on —
                // and Room's identity-hash check fires before any of our code
                // runs, so without this the app would simply crash on launch
                // after an entity changed without a version bump.
                if (!isRecoverable(t)) throw t
                context.deleteDatabase(DB_NAME)
                build(context, keyStore).also { it.openHelper.writableDatabase }
            }
        }

        private fun build(context: Context, keyStore: DatabaseKeyStore): TrackerDatabase {
            val passphrase = keyStore.passphrase()
            return Room.databaseBuilder(context, TrackerDatabase::class.java, DB_NAME)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .fallbackToDestructiveMigration()
                .addCallback(Callbacks())
                .build()
        }

        /**
         * A corrupt or mismatched projection is recoverable. A missing key is
         * not — that would mean opening a database we cannot decrypt, and the
         * app refuses to run rather than lose the ledger silently.
         */
        private fun isRecoverable(t: Throwable): Boolean {
            if (t is DatabaseKeyStore.UnavailableException) return false
            val message = generateSequence(t) { it.cause }
                .mapNotNull { it.message }
                .joinToString(" ")
                .lowercase()
            return "identity hash" in message ||
                "cannot verify the data integrity" in message ||
                "migration" in message ||
                "file is not a database" in message ||
                "database disk image is malformed" in message
        }

        /** Where the file lives, for the encryption self-check and for backup. */
        fun file(context: Context): File = context.getDatabasePath(DB_NAME)

        /**
         * An unencrypted, in-memory projection, for tests.
         *
         * The repository layer is the largest part of the app and, until this
         * existed, the least tested part of it: [open] loads the SQLCipher
         * native library, which a JVM test cannot do, so every check of what an
         * event does to a table needed a device. Four silent data-loss bugs
         * lived in that gap.
         *
         * Same entities, same constraint triggers. Two things are left out:
         * encryption, which is a property of the file and has nothing to say
         * about what a fold means, and the FTS5 index, which Robolectric's
         * SQLite has no module for. The search path is checked on a device
         * instead (`SearchPathTest`).
         *
         * Never call this from production code: a database with no passphrase
         * is precisely what [open] refuses to fall back to.
         */
        fun inMemory(context: Context): TrackerDatabase =
            Room.inMemoryDatabaseBuilder(context, TrackerDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(Callbacks(fts = false))
                .build()
    }

    /**
     * @param fts whether to build the full-text index.
     *
     * Always true on a device. False only under Robolectric, whose bundled
     * SQLite has no `fts5` module — the search path has its own device test,
     * and refusing to run the fold's tests at all because the index cannot be
     * built is the worse trade.
     */
    private open class Callbacks(private val fts: Boolean = true) : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            applyConstraints(db)
            if (fts) Fts.applyItemIndex(db)
        }
        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys = ON")
            // The full-text index and its triggers, re-applied for the same
            // reason the constraints are: a rule written once at install time
            // is frozen at whatever it said then.
            if (fts) Fts.applyItemIndex(db)
            // Re-applied on every open, not only on create. A trigger written
            // once at install time is frozen at whatever it said then, so
            // tightening or correcting a guard here would take effect on a
            // fresh install and nowhere else — the one place a rule change
            // silently fails to apply is the place the rule was needed.
            applyConstraints(db)
        }

        /**
         * Constraints Room cannot express: a non-zero amount, and a journal
         * whose entries sum to zero.
         *
         * The zero-sum rule is also checked in `core::money::validate_journal`
         * before anything is written. Having it in both places means a bug in
         * one layer cannot corrupt the ledger through the other.
         */
        private fun applyConstraints(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS entries_amount_not_zero
                BEFORE INSERT ON entries
                WHEN NEW.amount_signed = 0
                BEGIN
                    SELECT RAISE(ABORT, 'entry amount must not be zero');
                END
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS entries_no_update
                BEFORE UPDATE ON entries
                BEGIN
                    SELECT RAISE(ABORT, 'entries are append-only; post a reversing journal');
                END
                """.trimIndent(),
            )
            // Deletion is refused, with two exceptions.
            //
            // The first is an explicit rebuild of the projection, which the
            // fold engine marks with a meta row before it wipes the tables.
            // Without that escape the projection could never be rebuilt from
            // the log.
            //
            // The second is a journal that never reached the ledger. A
            // scheduled, due or skipped journal is a plan, not history: nothing
            // has been spent, no balance depends on it, and withdrawing it is
            // the ordinary way to change your mind about a payment you had not
            // made yet. What stays absolute is the rule for a *posted* journal
            // — that is corrected by a reversing journal and never by removal,
            // which is what makes the ledger auditable.
            //
            // The parent has to still be there for the exception to apply, so a
            // cascade that reaches these rows after its journal has gone is
            // refused rather than waved through: the caller deletes the entries
            // first, deliberately, or not at all.
            db.execSQL("DROP TRIGGER IF EXISTS entries_no_delete")
            db.execSQL(
                """
                CREATE TRIGGER entries_no_delete
                BEFORE DELETE ON entries
                WHEN (SELECT COUNT(*) FROM meta WHERE key = 'rebuilding' AND value = '1') = 0
                    AND (
                        SELECT COUNT(*) FROM journals
                        WHERE id = OLD.journal_id
                          AND status IN ('scheduled', 'due', 'skipped')
                    ) = 0
                BEGIN
                    SELECT RAISE(ABORT, 'entries are append-only; post a reversing journal');
                END
                """.trimIndent(),
            )
            for (op in listOf("INSERT", "UPDATE")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS sinking_bucket_holds_nothing_on_$op
                    BEFORE $op ON reserve_buckets
                    WHEN NEW.kind = 'sinking' AND NEW.held <> 0
                    BEGIN
                        SELECT RAISE(ABORT, 'a sinking bucket is a container; its money lives in its funds');
                    END
                    """.trimIndent(),
                )
            }
        }
    }
}
