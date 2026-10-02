package com.tanisman.tracker.di

import android.content.Context
import com.tanisman.tracker.data.assistant.AssistantDatabase
import com.tanisman.tracker.data.assistant.DocumentDao
import com.tanisman.tracker.data.assistant.JobDao
import com.tanisman.tracker.data.assistant.RawStore
import com.tanisman.tracker.data.assistant.SyncStateDao
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.dao.*
import com.tanisman.tracker.data.log.AppLogPaths
import com.tanisman.tracker.data.log.LogPaths
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun context(@ApplicationContext context: Context): Context = context

    @Provides
    @Singleton
    fun filesDir(@ApplicationContext context: Context): File = context.filesDir

    @Provides
    @Singleton
    fun logPaths(filesDir: File): LogPaths = AppLogPaths(filesDir)

    @Provides
    @Singleton
    fun keyStore(@ApplicationContext context: Context): DatabaseKeyStore = DatabaseKeyStore(context)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context, keyStore: DatabaseKeyStore): TrackerDatabase =
        TrackerDatabase.open(context, keyStore)

    /**
     * The assistant index and the raw store it is rebuilt from (ÜR-03).
     *
     * A second database rather than more tables in the first one: this holds
     * other apps' data, is never backed up, and can be deleted at any time
     * without touching the ledger.
     */
    @Provides
    @Singleton
    fun assistantDatabase(
        @ApplicationContext context: Context,
        keyStore: DatabaseKeyStore,
    ): AssistantDatabase = AssistantDatabase.open(context, keyStore)

    @Provides
    @Singleton
    fun rawStore(filesDir: File, keyStore: DatabaseKeyStore): RawStore = RawStore(
        root = File(File(filesDir, "assistant"), "raw").apply { mkdirs() },
        key = keyStore.keyFor(DatabaseKeyStore.RAW_STORE),
    )

    @Provides fun documents(db: AssistantDatabase): DocumentDao = db.documents()
    @Provides fun syncState(db: AssistantDatabase): SyncStateDao = db.syncState()
    @Provides fun jobs(db: AssistantDatabase): JobDao = db.jobs()

    @Provides fun items(db: TrackerDatabase): ItemDao = db.items()
    @Provides fun links(db: TrackerDatabase): ItemLinkDao = db.links()
    @Provides fun embeddings(db: TrackerDatabase): EmbeddingDao = db.embeddings()
    @Provides fun topics(db: TrackerDatabase): TopicDao = db.topics()
    @Provides fun prayerTimes(db: TrackerDatabase): PrayerTimeDao = db.prayerTimes()
    @Provides fun quarters(db: TrackerDatabase): QuarterDao = db.quarters()
    @Provides fun blocks(db: TrackerDatabase): BlockDao = db.blocks()
    @Provides fun offplan(db: TrackerDatabase): OffplanDao = db.offplan()
    @Provides fun weekReviews(db: TrackerDatabase): WeekReviewDao = db.weekReviews()
    @Provides fun meta(db: TrackerDatabase): MetaDao = db.meta()
    @Provides fun money(db: TrackerDatabase): MoneyDao = db.money()
}
