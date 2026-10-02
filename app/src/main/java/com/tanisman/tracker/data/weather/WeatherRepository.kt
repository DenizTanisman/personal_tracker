package com.tanisman.tracker.data.weather

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.MetaEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The one thing in this app that asks somebody else a question about the user.
 *
 * Everything else — the ledger, the plan, the archive — is answered from the
 * device. Weather cannot be: there is no provider to read the installed weather
 * app's forecast, so the app has to fetch its own (contract §2).
 *
 * Three rules, all of them costing something:
 *
 * - **The coordinates are rounded to two decimals before they leave**, about a
 *   kilometre. Forecast resolution is far coarser than that, so nothing is
 *   gained by sending more — and what is sent at full precision is a home
 *   address to the metre (contract §8).
 * - **The widget never fetches.** A worker fetches and writes the cache; the
 *   widget reads the cache like every other widget in this app. A widget that
 *   made the call itself would drain the battery invisibly and fail silently
 *   offline.
 * - **A failed fetch keeps the last answer and its age.** Showing nothing when
 *   the network is down is worse than showing this morning's temperature with
 *   the time it was taken.
 */
@Singleton
class WeatherRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: TrackerDatabase,
) {

    data class Reading(
        val temperatureC: Double,
        val code: Int,
        /** Epoch millis the fetch succeeded at. */
        val takenAt: Long,
    ) {
        val look: WeatherCode.Look get() = WeatherCode.of(code)
    }

    fun canLocate(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun cached(): Reading? = withContext(Dispatchers.IO) {
        val raw = db.meta().get(KEY) ?: return@withContext null
        runCatching {
            val o = Json.parseToJsonElement(raw).jsonObject
            Reading(
                temperatureC = o["t"]?.jsonPrimitive?.doubleOrNull ?: return@runCatching null,
                code = o["c"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                takenAt = o["at"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
            )
        }.getOrNull()
    }

    /**
     * Fetch and cache, or leave the cache alone.
     *
     * @return the new reading, or null when there was no location, no
     *   permission or no answer — in every one of those cases the previous
     *   reading stays, because a stale temperature beats a blank.
     */
    suspend fun refresh(): Reading? = withContext(Dispatchers.IO) {
        if (!canLocate()) return@withContext null
        val (lat, lon) = coarseLocation() ?: return@withContext null
        val reading = runCatching { fetch(lat, lon) }.getOrNull() ?: return@withContext null
        db.meta().put(
            MetaEntity(
                KEY,
                """{"t":${reading.temperatureC},"c":"${reading.code}","at":"${reading.takenAt}"}""",
            ),
        )
        reading
    }

    /**
     * The last position the device already knows, rounded.
     *
     * Deliberately not a location *request*: asking for a fresh fix turns on
     * the radio for a forecast that is the same either way. Whatever the phone
     * last recorded is accurate to far better than the two decimals this keeps.
     */
    private fun coarseLocation(): Pair<Double, Double>? = lastKnown()?.let {
        round(it.latitude) to round(it.longitude)
    }

    /**
     * The last position the phone already has, from whichever provider has one.
     *
     * **Fused first.** It is the one that actually holds a recent position on a
     * modern device, and — unlike the passive provider — it is readable with
     * coarse permission alone. Passive throws `SecurityException` without
     * `ACCESS_FINE_LOCATION`, which is a permission this app has no business
     * holding for a forecast: the failure is silent, so the weather slot simply
     * said "henüz alınmadı" for ever while the position sat there unread.
     */
    internal fun lastKnown(): android.location.Location? {
        if (!canLocate()) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = buildList {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
        }
        return providers.firstNotNullOfOrNull { provider ->
            runCatching {
                if (manager.isProviderEnabled(provider)) {
                    manager.getLastKnownLocation(provider)
                } else {
                    null
                }
            }.getOrNull()
        }
    }

    /** Why there is no reading, in a sentence the user can act on. */
    fun diagnose(reading: Reading?): String = when {
        !canLocate() -> "Konum izni yok"
        lastKnown() == null -> "Cihazda kayıtlı konum yok — haritayı bir kez aç"
        reading == null -> "Konum var, henüz veri alınmadı"
        else -> "Son okuma: ${"%.1f".format(reading.temperatureC)}° · ${reading.look.label}"
    }

    /** Two decimals, about a kilometre. */
    private fun round(value: Double): Double = Math.round(value * 100.0) / 100.0

    private fun fetch(lat: Double, lon: Double): Reading? {
        val url = URL(
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code&timezone=auto",
        )
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = false
            requestMethod = "GET"
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            // A cap, so a wrong answer or a hostile one cannot hold the worker
            // open reading an endless body.
            val body = connection.inputStream.bufferedReader()
                .use { it.readText().take(MAX_BODY) }
            val current = Json.parseToJsonElement(body).jsonObject["current"] as? JsonObject
                ?: return null
            val temperature = current["temperature_2m"]?.jsonPrimitive?.doubleOrNull ?: return null
            val code = current["weather_code"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?.toInt() ?: 0
            return Reading(temperature, code, System.currentTimeMillis())
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val KEY = "weather_current"
        const val TIMEOUT_MS = 8_000
        const val MAX_BODY = 8_192
    }
}
