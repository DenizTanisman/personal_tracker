package com.tanisman.tracker.overlay

import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The radial menu's two invariants, which are geometry and therefore testable
 * without a device: every slot lands on screen, and every filled slot is
 * reachable by a screen reader.
 *
 * Both were broken. The fan spanned 198°, so its end slots leaned back over the
 * edge it had just opened away from, and the whole thing was one unlabelled
 * `Canvas` to accessibility.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RadialMenuViewTest {

    private fun menu(): RadialMenuView =
        RadialMenuView(ApplicationProvider.getApplicationContext(), onSelect = {}, onDismiss = {})

    private fun laidOut(width: Int, height: Int): RadialMenuView = menu().apply {
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    /** Every dock position, including the four corners. */
    @Test
    fun no_slot_ever_leaves_the_screen() {
        val w = 1440
        val h = 3120
        val view = laidOut(w, h)
        val radius = view.slotRadiusPx

        for (x in listOf(100, 400, 720, 1100, 1340)) {
            for (y in listOf(150, 900, 1560, 2400, 2980)) {
                view.openAt(x.toFloat(), y.toFloat())
                view.slotCentresForTest.forEachIndexed { index, centre ->
                    assertThat(centre.x - radius).isAtLeast(0f)
                    assertThat(centre.x + radius).isAtMost(w.toFloat())
                    assertThat(centre.y - radius).isAtLeast(0f)
                    assertThat(centre.y + radius).isAtMost(h.toFloat())
                    assertThat(index).isLessThan(RadialMenuView.Slot.entries.size)
                }
            }
        }
    }

    @Test
    fun slots_do_not_overlap_each_other() {
        val view = laidOut(1440, 3120)
        view.openAt(1340f, 1560f)
        val centres = view.slotCentresForTest
        val diameter = view.slotRadiusPx * 2
        for (i in centres.indices) {
            for (j in i + 1 until centres.size) {
                val dx = centres[i].x - centres[j].x
                val dy = centres[i].y - centres[j].y
                assertThat(kotlin.math.hypot(dx, dy)).isAtLeast(diameter)
            }
        }
    }

    /** 48 dp is the minimum touch target; the slot is a circle, so 2r must clear it. */
    @Test
    fun a_slot_is_at_least_the_minimum_touch_target() {
        val view = laidOut(1440, 3120)
        val density = view.resources.displayMetrics.density
        assertThat(view.slotRadiusPx * 2 / density).isAtLeast(48f)
    }

    @Test
    fun every_filled_slot_is_reachable_by_a_screen_reader() {
        val view = laidOut(1440, 3120)
        view.openAt(1340f, 1560f)
        val provider = view.accessibilityNodeProvider
        assertThat(provider).isNotNull()

        val labels = RadialMenuView.Slot.entries
            .filter { it.filled }
            .map { it.label }
        val found = RadialMenuView.Slot.entries.indices.mapNotNull { id ->
            provider!!.createAccessibilityNodeInfo(id)?.contentDescription?.toString()
        }.filter { it.isNotEmpty() }

        assertThat(found).containsAtLeastElementsIn(labels)
    }
}
