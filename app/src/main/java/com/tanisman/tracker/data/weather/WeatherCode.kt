package com.tanisman.tracker.data.weather

/**
 * WMO weather codes, as a glyph and a word.
 *
 * A glyph alone is guesswork at widget size — a sun and a haze are two yellow
 * circles — so every code carries a Turkish word as well. This is the same rule
 * the plan widgets follow for block state: never colour or shape alone.
 */
object WeatherCode {

    data class Look(val glyph: String, val label: String)

    fun of(code: Int): Look = when (code) {
        0 -> Look("☀", "açık")
        1 -> Look("🌤", "az bulutlu")
        2 -> Look("⛅", "parçalı")
        3 -> Look("☁", "kapalı")
        45, 48 -> Look("🌫", "sisli")
        51, 53, 55 -> Look("🌦", "çisenti")
        56, 57 -> Look("🌧", "dondurucu çisenti")
        61, 63, 65 -> Look("🌧", "yağmurlu")
        66, 67 -> Look("🌧", "dondurucu yağmur")
        71, 73, 75, 77 -> Look("🌨", "karlı")
        80, 81, 82 -> Look("🌧", "sağanak")
        85, 86 -> Look("🌨", "kar sağanağı")
        95 -> Look("⛈", "gök gürültülü")
        96, 99 -> Look("⛈", "dolu")
        else -> Look("·", "—")
    }
}
