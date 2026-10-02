package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Reads and writes `config.json`, which lives in the projection's `meta` table
 * and is sourced from `config_updated` events like everything else.
 */
@Singleton
class ConfigRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val _config = MutableStateFlow(AppConfig())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    suspend fun load(): AppConfig {
        val stored = db.meta().get(Projector.KEY_CONFIG)
        val parsed = if (stored.isNullOrBlank()) {
            AppConfig()
        } else {
            // A config that will not parse falls back to the defaults rather
            // than crashing the app on launch; the user can then fix it from
            // the settings screen instead of from a file they cannot reach.
            runCatching { json.decodeFromString<AppConfig>(stored) }.getOrElse { AppConfig() }
        }
        // A default the user never touched is not a decision to be preserved.
        // The meal windows have no screen that can change them, so finding the
        // old set unchanged means finding what the app once shipped with.
        val migrated = if (parsed.meals == MealWindowConfig.SUPERSEDED) {
            parsed.copy(meals = MealWindowConfig.DEFAULTS)
        } else {
            parsed
        }
        _config.value = migrated
        return migrated
    }

    /** @return the validation errors, or an empty list when the config was saved. */
    suspend fun save(config: AppConfig): List<String> {
        val errors = config.validate()
        if (errors.isNotEmpty()) return errors
        val text = json.encodeToString(AppConfig.serializer(), config)
        val event = log.append(
            EventType.CONFIG_UPDATED,
            buildJsonObject {
                put("json", text)
                put("at", OffsetDateTime.now().toString())
            },
        )
        projector.applyLive(event)
        _config.value = config
        return emptyList()
    }

    fun current(): AppConfig = _config.value
}
