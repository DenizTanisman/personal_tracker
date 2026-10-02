package com.tanisman.tracker.widget.hub

import com.tanisman.tracker.data.weather.WeatherCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every WMO code the forecast can return has to say something.
 *
 * A glyph alone is guesswork at widget size — a sun and a haze are both yellow
 * circles — which is the same rule the plan widgets follow for block state:
 * never shape or colour alone.
 */
class WeatherCodeTest {

    @Test
    fun `every documented code has a word, not just a glyph`() {
        val documented = listOf(
            0, 1, 2, 3, 45, 48, 51, 53, 55, 56, 57, 61, 63, 65,
            66, 67, 71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99,
        )
        documented.forEach { code ->
            val look = WeatherCode.of(code)
            assertTrue("code $code has no glyph", look.glyph.isNotBlank())
            assertTrue("code $code has no label", look.label.isNotBlank())
            assertNotEquals("code $code fell through to the default", "—", look.label)
        }
    }

    @Test
    fun `an unknown code does not crash and does not claim to know`() {
        val look = WeatherCode.of(12345)
        assertEquals("—", look.label)
    }

    @Test
    fun `clear and overcast are told apart by their words`() {
        assertNotEquals(WeatherCode.of(0).label, WeatherCode.of(3).label)
    }
}
