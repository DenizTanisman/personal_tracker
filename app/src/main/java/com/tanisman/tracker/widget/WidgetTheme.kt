package com.tanisman.tracker.widget

import androidx.glance.unit.ColorProvider
import com.tanisman.tracker.R

/**
 * Widget colour tokens.
 *
 * Each one points at a colour resource with a `values-night` counterpart, so
 * the platform resolves the theme rather than the code branching on it. Glance
 * 1.1 has no day/night `ColorProvider` factory, and a colour chosen in Kotlin
 * would be baked into the `RemoteViews` at render time — a widget that only
 * caught up with a theme change the next time something else happened to
 * refresh it.
 *
 * Two rules hold across every widget here:
 *
 * 1. **Blue always means completed work.** Nowhere in these widgets does blue
 *    mean "selected", "primary" or "brand".
 * 2. **Red, amber and orange only ever mark a problem, and never appear
 *    alone.** Amber on the light surface is below 3:1 contrast, so it is
 *    illegal to use without the glyph and the word beside it. Red (`kaçtı`) and
 *    orange (`ertelendi`) sit at ΔE 13.9 under deuteranopia — close enough that
 *    colour cannot separate them, which is why every row carries a glyph and a
 *    word as well.
 *
 * The values themselves, and why light and dark are not an inversion of each
 * other, are in `res/values/widget_colors.xml`.
 */
object WidgetColors {
    val Surface: ColorProvider = ColorProvider(R.color.widget_surface)
    val SurfaceTint: ColorProvider = ColorProvider(R.color.widget_surface_tint)

    val Ink: ColorProvider = ColorProvider(R.color.widget_ink)
    val InkMuted: ColorProvider = ColorProvider(R.color.widget_ink_muted)
    val InkFaint: ColorProvider = ColorProvider(R.color.widget_ink_faint)
    val Grid: ColorProvider = ColorProvider(R.color.widget_grid)

    /** Completed work. The only thing this blue ever means. */
    val Fill: ColorProvider = ColorProvider(R.color.widget_fill)

    /** Work that happened but was not planned — a lighter step of the same ramp. */
    val FillLight: ColorProvider = ColorProvider(R.color.widget_fill_light)

    /** The empty part of a meter: time budgeted and not yet spent. */
    val Track: ColorProvider = ColorProvider(R.color.widget_track)

    /** The pace mark, carrying the whole "am I behind" answer in two pixels. */
    val Tick: ColorProvider = ColorProvider(R.color.widget_tick)

    val Good: ColorProvider = ColorProvider(R.color.widget_good)
    val Warning: ColorProvider = ColorProvider(R.color.widget_warning)
    val Critical: ColorProvider = ColorProvider(R.color.widget_critical)

    /** Deferred by hand or by midnight. Always beside a glyph and a word. */
    val Deferred: ColorProvider = ColorProvider(R.color.widget_deferred)

    val CriticalTint: ColorProvider = ColorProvider(R.color.widget_critical_tint)
    val DeferredTint: ColorProvider = ColorProvider(R.color.widget_deferred_tint)
    val ActiveTint: ColorProvider = ColorProvider(R.color.widget_active_tint)

    val Button: ColorProvider = ColorProvider(R.color.widget_button)
    val OnFill: ColorProvider = ColorProvider(R.color.widget_on_fill)
}

/**
 * The glyphs that carry state when colour cannot.
 *
 * Text, not drawables: a widget row is 12 sp and an icon at that size is a
 * smudge, while these render on the text baseline and survive being scaled,
 * screenshot, and read by someone who cannot separate the two oranges.
 */
object WidgetGlyphs {
    const val DONE = "✓"
    const val MISSED = "✕"
    const val DEFERRED = "⏵"
    const val ACTIVE = "▶"
    const val BEHIND = "▼"
    const val ON_TRACK = "●"
    const val NOT_STARTED = "○"
    const val SIGNAL = "⚠"
}
