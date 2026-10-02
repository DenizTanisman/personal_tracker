package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.CountdownEntity
import com.tanisman.tracker.data.db.entity.ReminderEntity
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.Ulid
import java.time.LocalDate
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Standing reminders and countdowns.
 *
 * Both are event-sourced like everything else, which is the point: a reminder
 * the user set and a date they typed are theirs, and neither should live only
 * in `SharedPreferences` or in the launcher's widget options, where a restore
 * does not bring them back.
 */
@Singleton
class ReminderRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
    private val config: ConfigRepository,
) {
    // ------------------------------------------------------------- reminders

    fun reminders(): Flow<List<ReminderEntity>> = db.reminders().all()

    suspend fun activeReminders(): List<ReminderEntity> = db.reminders().activeOnce()

    suspend fun reminder(id: String): ReminderEntity? = db.reminders().byId(id)

    /**
     * Create or replace a reminder.
     *
     * @param id pass an existing id to edit, null to create. An edit writes
     *   `reminder_updated` rather than mutating the created event: the log is
     *   append-only, so the original wording stays readable.
     */
    suspend fun save(
        id: String? = null,
        label: String,
        text: String,
        startDate: LocalDate,
        endDate: LocalDate?,
        startTime: String,
        endTime: String,
        intervalMin: Int,
        days: String = "",
        silent: Boolean = false,
        active: Boolean = true,
    ): String {
        val existing = id?.let { db.reminders().byId(it) }
        val reminderId = id ?: Ulid.generate()
        val event = log.append(
            if (existing == null) EventType.REMINDER_CREATED else EventType.REMINDER_UPDATED,
            buildJsonObject {
                put("id", reminderId)
                put("label", label)
                put("text", text)
                put("startDate", startDate.toString())
                endDate?.let { put("endDate", it.toString()) }
                put("startTime", startTime)
                put("endTime", endTime)
                put("intervalMin", intervalMin)
                put("days", days)
                put("silent", silent)
                put("active", active)
                // An edit keeps the original creation time, so the list does not
                // reshuffle every time a reminder is paused.
                put("createdAt", existing?.createdAt ?: OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        return reminderId
    }

    suspend fun setActive(id: String, active: Boolean) {
        val existing = db.reminders().byId(id) ?: return
        save(
            id = id,
            label = existing.label,
            text = existing.text,
            startDate = LocalDate.parse(existing.startDate),
            endDate = existing.endDate?.let(LocalDate::parse),
            startTime = existing.startTime,
            endTime = existing.endTime,
            intervalMin = existing.intervalMin,
            days = existing.days,
            silent = existing.silent,
            active = active,
        )
    }

    suspend fun deleteReminder(id: String) {
        val event = log.append(
            EventType.REMINDER_DELETED,
            buildJsonObject {
                put("id", id)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Put the reminders the app ships with in place, exactly once.
     *
     * The guard is a list of seeded ids in `config.json`, not the presence of
     * the row. A row can be absent because the user deleted it, and a seed that
     * checked only for absence would resurrect it on the next launch — which is
     * the single most annoying behaviour a reminder can have. The config is
     * itself event-sourced, so the marker survives the projection being dropped
     * and replayed.
     *
     * @return how many reminders were created.
     */
    suspend fun seedDefaults(today: LocalDate = LocalDate.now()): Int = withContext(Dispatchers.IO) {
        val cfg = config.load()
        val already = cfg.seededReminders.toSet()
        var created = 0
        for (seed in DEFAULT_REMINDERS) {
            if (seed.id in already) continue
            save(
                id = seed.id,
                label = seed.label,
                text = seed.text,
                startDate = today,
                endDate = seed.days?.let { today.plusDays(it - 1L) },
                startTime = seed.startTime,
                endTime = seed.endTime,
                intervalMin = seed.intervalMin,
            )
            created++
        }
        if (created > 0) {
            config.save(cfg.copy(seededReminders = (already + DEFAULT_REMINDERS.map { it.id }).toList()))
        }
        created
    }

    // ------------------------------------------------------------ countdowns

    fun countdowns(): Flow<List<CountdownEntity>> = db.countdowns().all()

    suspend fun countdownsOnce(): List<CountdownEntity> = db.countdowns().allOnce()

    suspend fun countdown(id: String): CountdownEntity? = db.countdowns().byId(id)

    suspend fun saveCountdown(id: String?, label: String, targetDate: LocalDate): String {
        val existing = id?.let { db.countdowns().byId(it) }
        val countdownId = id ?: Ulid.generate()
        val event = log.append(
            if (existing == null) EventType.COUNTDOWN_CREATED else EventType.COUNTDOWN_UPDATED,
            buildJsonObject {
                put("id", countdownId)
                put("label", label)
                put("targetDate", targetDate.toString())
                put("createdAt", existing?.createdAt ?: OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        return countdownId
    }

    suspend fun deleteCountdown(id: String) {
        val event = log.append(
            EventType.COUNTDOWN_DELETED,
            buildJsonObject {
                put("id", id)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
    }

    /**
     * Dates a countdown could sensibly be created for, offered by the
     * configuration screen: every subject deadline the current quarter declares.
     * Typing a date the app already knows is work the app can do instead.
     */
    suspend fun deadlineSuggestions(): List<Pair<String, LocalDate>> = withContext(Dispatchers.IO) {
        val quarter = db.quarters().currentOnce() ?: return@withContext emptyList()
        db.quarters().subjectsOnce(quarter.id).mapNotNull { subject ->
            val date = subject.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: return@mapNotNull null
            subject.name to date
        }
    }

    private data class Seed(
        val id: String,
        val label: String,
        val text: String,
        val startTime: String,
        val endTime: String,
        val intervalMin: Int,
        /** How many days it runs for, inclusive of the first. Null means forever. */
        val days: Long?,
    )

    private companion object {
        /**
         * Shipped reminders.
         *
         * The id is fixed and versioned rather than generated, so that seeding
         * is idempotent and a future change to the wording can ship as a new id
         * without silently rewriting a reminder the user has since edited.
         */
        val DEFAULT_REMINDERS = listOf(
            Seed(
                id = "seed-breath-v1",
                label = "Nefes",
                text = "10x derin sakin nefes. Omuz çene rahatla",
                startTime = "10:00",
                endTime = "22:00",
                intervalMin = 60,
                days = 30,
            ),
        )
    }
}
