package com.tanisman.tracker.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * One palette, used by the app, the widgets and the overlay.
 *
 * The semantic colours below are not decoration. `Imminent`, `Active` and
 * `Dimmed` encode the block colour rule from M10.3, and `Deficit` is the only
 * red the money screens use — a figure that is merely large is never red,
 * because red has to keep meaning "you cannot afford this".
 */
object TrackerColors {
    /*
     * A navy with some blue actually left in it.
     *
     * The first palette was a desaturated slate — correct, legible and flat,
     * the kind of dark theme that reads as "grey with a hint of regret". These
     * are the same hues carried further round: the ground keeps a little of the
     * blue it is named after, and every accent is a step or two more saturated,
     * which is what makes a screen of figures look lit rather than printed.
     */
    val Ink = Color(0xFF0A1120)
    val Surface = Color(0xFF0F1828)
    val SurfaceHigh = Color(0xFF1A2740)
    val Outline = Color(0xFF3A4A66)

    val Primary = Color(0xFF5AA0FF)
    val PrimaryDim = Color(0xFF1E4B8F)
    val OnPrimary = Color(0xFF04101F)

    val Text = Color(0xFFE9EFFA)
    val TextMuted = Color(0xFF9FB3D0)
    val TextFaint = Color(0xFF64789A)

    /** A block happening now. */
    val Active = Color(0xFF5AA0FF)
    /** Starting inside the warning window. */
    val Imminent = Color(0xFFFF5A5F)
    /** Anything past, in either direction from today. */
    val Dimmed = Color(0xFF64789A)

    val Done = Color(0xFF34D399)
    val Snoozed = Color(0xFFF5A524)
    val Missed = Color(0xFFA78BFA)

    /*
     * Block-type colours for the stripe between the time and the title.
     *
     * These are a separate ramp from the state colours above, and that is the
     * point. They were originally borrowed from them — `prayer` reused the
     * green that means income, `film` the purple that means missed — with three
     * consequences: prayer and sport came out *identically* green, `meal` and
     * `routine` had no entry at all and fell through to the near-invisible
     * outline colour, and any future change to a state colour would silently
     * repaint an unrelated kind of block.
     *
     * Grouped so the day reads at a glance: work is blue, commitments somebody
     * else set are grey, life is warm, and prayer has a hue of its own.
     */
    /** Study — the work the quarter is made of. */
    val TypeStudy = Color(0xFF5AA0FF)
    /** Task — work that is not a subject. */
    val TypeTask = Color(0xFF7DD3FC)
    /** Routine — news, research: upkeep that counts but makes no progress. */
    val TypeRoutine = Color(0xFFA5B4FC)
    /** Class — somebody else set this time. */
    val TypeClass = Color(0xFF94A3B8)
    /** Dorm / Akşam dersi — likewise, and quieter. */
    val TypeDorm = Color(0xFF6B7C99)
    /** Prayer — its own hue, deliberately not the sport green it used to share. */
    val TypePrayer = Color(0xFF2DD4BF)
    val TypeSport = Color(0xFF34D399)
    val TypeMeal = Color(0xFFFB923C)
    val TypeSocial = Color(0xFFFBBF24)
    val TypeFilm = Color(0xFFA78BFA)
    /** Buffer — deliberately faint: it is space, not an activity. */
    val TypeBuffer = Color(0xFF4A5B78)

    val Income = Color(0xFF34D399)
    val Outflow = Color(0xFFE9EFFA)
    val Deficit = Color(0xFFFF5A5F)
    val Reserve = Color(0xFF5AA0FF)
    val Debt = Color(0xFFF5A524)
}

private val DarkScheme = darkColorScheme(
    primary = TrackerColors.Primary,
    onPrimary = TrackerColors.OnPrimary,
    primaryContainer = TrackerColors.PrimaryDim,
    onPrimaryContainer = Color(0xFFD6E6FF),
    /*
     * Secondary stays in the blue family on purpose.
     *
     * Material paints the navigation bar's selected pill with
     * `secondaryContainer`, so a teal secondary put a green badge under a blue
     * app's tab — the one piece of colour on every screen, in the wrong family.
     */
    secondary = Color(0xFF8AB4FF),
    onSecondary = Color(0xFF04101F),
    secondaryContainer = Color(0xFF1E3A66),
    onSecondaryContainer = Color(0xFFD6E6FF),
    tertiary = Color(0xFF43D3C0),
    onTertiary = Color(0xFF04211D),
    tertiaryContainer = Color(0xFF11453E),
    onTertiaryContainer = Color(0xFFBFF3EA),
    background = TrackerColors.Ink,
    onBackground = TrackerColors.Text,
    surface = TrackerColors.Surface,
    onSurface = TrackerColors.Text,
    surfaceVariant = Color(0xFF243146),
    onSurfaceVariant = TrackerColors.TextMuted,
    surfaceTint = TrackerColors.Primary,
    /*
     * The five container tones, named rather than left to the baseline.
     *
     * Material fills anything unset from its own palette, which is a lilac-grey
     * — so a card that asked for `surfaceContainer` came out a different family
     * of colour from the screen it sat on. These are one ramp, each step a
     * little lighter and a little bluer, which is what gives a card an edge
     * without drawing one.
     */
    surfaceContainerLowest = Color(0xFF070C17),
    surfaceContainerLow = Color(0xFF101A2B),
    surfaceContainer = Color(0xFF162238),
    surfaceContainerHigh = Color(0xFF1D2C45),
    surfaceContainerHighest = Color(0xFF243553),
    inverseSurface = TrackerColors.Text,
    inverseOnSurface = TrackerColors.Ink,
    outline = TrackerColors.Outline,
    outlineVariant = Color(0xFF27364B),
    error = TrackerColors.Deficit,
    onError = Color(0xFF2B0407),
    errorContainer = Color(0xFF5C1417),
    onErrorContainer = Color(0xFFFFD9DA),
    scrim = Color(0xFF000000),
)

/**
 * The light scheme is written out in full.
 *
 * Material 3 fills anything left unset from its own baseline, which is purple —
 * so a partially specified scheme produces a blue app with a lilac navigation
 * indicator and lilac chips. Every role the app actually renders is named here.
 */
private val LightScheme = lightColorScheme(
    primary = Color(0xFF1D5BD6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF0B2A5C),
    secondary = Color(0xFF3C6BB8),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E2FF),
    onSecondaryContainer = Color(0xFF0B2A5C),
    tertiary = Color(0xFF0E7C6B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC5F2E9),
    onTertiaryContainer = Color(0xFF05302A),
    background = Color(0xFFF4F7FC),
    onBackground = Color(0xFF0A1120),
    surface = Color(0xFFFBFCFF),
    onSurface = Color(0xFF0A1120),
    surfaceVariant = Color(0xFFE3EAF5),
    onSurfaceVariant = Color(0xFF44546E),
    surfaceTint = Color(0xFF1D5BD6),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F8FD),
    surfaceContainer = Color(0xFFEFF3FA),
    surfaceContainerHigh = Color(0xFFE7EDF7),
    surfaceContainerHighest = Color(0xFFDFE7F4),
    inverseSurface = Color(0xFF16223A),
    inverseOnSurface = Color(0xFFE9EFFA),
    outline = Color(0xFF7D8FA9),
    outlineVariant = Color(0xFFC6D2E3),
    error = Color(0xFFD32F35),
    onError = Color.White,
    errorContainer = Color(0xFFFFDBDC),
    onErrorContainer = Color(0xFF5C1417),
    scrim = Color(0xFF000000),
)

/**
 * Rounder than Material's baseline, on purpose.
 *
 * Every card, sheet and field on these screens is a container of figures, and a
 * softer corner is what stops a screen of six stacked containers reading as a
 * spreadsheet. One scale, so nothing has to choose a radius by hand.
 */
val TrackerShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Tabular figures matter more than anything else in the type scale here: a
 * ledger whose digits shift width as the numbers change is unreadable at a
 * glance, and glancing is the whole interaction.
 */
val TrackerTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Light,
        fontSize = 34.sp,
        lineHeight = 40.sp,
    ),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

/** Monospaced digits for every figure in the ledger and every clock time. */
val MonoNumber = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 15.sp)

@Composable
fun TrackerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = TrackerTypography,
        shapes = TrackerShapes,
        content = content,
    )
}
