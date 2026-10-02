package com.tanisman.tracker

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.AppLogPaths
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * C13's open question, pinned down: re-importing a week mid-week corrects the
 * plan without erasing what already happened to it.
 *
 * On a device because the projection is SQLCipher, and SQLCipher needs its
 * native library.
 */
@RunWith(AndroidJUnit4::class)
class WeekReimportTest {

    private lateinit var db: TrackerDatabase
    private lateinit var log: EventLog
    private lateinit var projector: Projector
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        tempDir = File(context.cacheDir, "week-reimport-" + System.nanoTime()).apply { mkdirs() }
        db = TrackerDatabase.open(context, DatabaseKeyStore(context))
        log = EventLog(AppLogPaths(tempDir))
        projector = Projector(db, log)
        runBlocking { db.blocks().clear() }
    }

    @After
    fun tearDown() {
        runBlocking { db.blocks().clear() }
        db.close()
        tempDir.deleteRecursively()
    }

    private suspend fun loadWeek(vararg ids: Pair<String, String>) {
        val event = log.append(
            EventType.WEEK_LOADED,
            buildJsonObject {
                put("week", WEEK)
                put("quarterRef", "2026-Q4")
                put("cutLevel", 0)
                put("loadedAt", "2026-09-07T22:00:00+03:00")
                putJsonArray("blocks") {
                    ids.forEach { (id, start) ->
                        add(
                            buildJsonObject {
                                put("id", id)
                                put("date", "2026-09-07")
                                put("day", "mon")
                                put("start", start)
                                put("durMin", 60)
                                put("type", "study")
                                put("title", "Blok $id")
                                put("notify", "default")
                                put("computed", false)
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
    }

    private suspend fun setState(id: String, state: String) {
        val event = log.append(
            EventType.BLOCK_STATE_CHANGED,
            buildJsonObject {
                put("id", id)
                put("state", state)
                put("at", "2026-09-07T12:00:00+03:00")
            },
        )
        projector.applyLive(event)
    }

    @Test
    fun a_reimport_keeps_what_already_happened_and_takes_the_new_times() = runBlocking {
        loadWeek("b1" to "09:00", "b2" to "11:00", "b3" to "15:00")
        setState("b1", "done")
        setState("b2", "missed")

        // Same week, b3 dropped, b1 and b2 moved.
        loadWeek("b1" to "10:00", "b2" to "12:30")

        val after = db.blocks().forWeekOnce(WEEK).associateBy { it.id }

        // The file owns the shape...
        assertThat(after.getValue("b1").start).isEqualTo("10:00")
        assertThat(after.getValue("b2").start).isEqualTo("12:30")
        // ...the device owns what happened.
        assertThat(after.getValue("b1").state).isEqualTo("done")
        assertThat(after.getValue("b2").state).isEqualTo("missed")
        assertThat(after.getValue("b2").missCount).isEqualTo(1)
        // b3 was only ever planned, and the new file does not declare it.
        assertThat(after).doesNotContainKey("b3")
    }

    @Test
    fun a_block_that_already_happened_survives_being_dropped_from_the_file() = runBlocking {
        loadWeek("b1" to "09:00", "b2" to "11:00")
        setState("b1", "done")

        loadWeek("b2" to "11:00")

        val after = db.blocks().forWeekOnce(WEEK).associateBy { it.id }
        assertThat(after.keys).containsExactly("b1", "b2")
        assertThat(after.getValue("b1").state).isEqualTo("done")
    }

    private companion object {
        const val WEEK = "2026-W37"
    }
}
