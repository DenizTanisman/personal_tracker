package com.tanisman.tracker.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tanisman.tracker.ui.theme.MonoNumber
import com.tanisman.tracker.ui.theme.TrackerColors

/** A section heading with an optional trailing count. */
@Composable
fun SectionHeader(title: String, count: Int? = null, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(TR),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
        )
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        action?.invoke()
    }
}

/** The one place a figure is rendered, so alignment never drifts between screens. */
@Composable
fun Figure(
    label: String,
    value: String,
    tone: Color = MaterialTheme.colorScheme.onSurface,
    caption: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MonoNumber.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
            color = tone,
            // Three figures share the width, and a six-digit lira amount was
            // wrapping its currency symbol onto a line of its own. One line,
            // slightly smaller, is better than a number broken in half.
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
        )
        if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The small round choice used everywhere a question has a handful of answers.
 *
 * Thirteen screens reach for this, which is why its size is not a detail. It
 * used to draw at about 26 dp tall — comfortably under the 48 dp a finger
 * actually needs — and a tap that lands next to a priority rather than on it
 * costs a second and a bit of trust every time. The padding that makes it look
 * right is kept; the touch target is grown underneath it, where it changes
 * nothing about how the row is laid out.
 *
 * It also says what it is now. A pill was a `Surface` with a click on it, so a
 * screen reader called it a label, announced nothing about being chosen, and
 * gave no hint that tapping would do something.
 */
@Composable
fun Pill(
    text: String,
    selected: Boolean = false,
    tone: Color = MaterialTheme.colorScheme.primary,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(50)
    Surface(
        shape = shape,
        color = if (selected) tone.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(1.dp, tone) else null,
        modifier = Modifier.then(
            if (onClick != null) {
                Modifier
                    .semantics { role = Role.Button; this.selected = selected }
                    .clickable(onClick = onClick)
                    // Height only. A minimum width turns "A→Z" and "Yok" into
                    // circles, and a row of category pills into a row of
                    // buttons that all look the same size — the width has to
                    // stay the width of the word.
                    .heightIn(min = 40.dp)
            } else {
                Modifier
            },
        ),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxHeight()) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) tone else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/** Used wherever a list is empty for a reason worth explaining. */
@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(24.dp),
    )
}

/**
 * A banner that must be noticed but not dismissed: the internal-debt line, the
 * uncovered-transaction warning, a stale contract.
 */
@Composable
fun WarningBanner(
    title: String,
    body: String? = null,
    tone: Color = TrackerColors.Debt,
    action: (@Composable () -> Unit)? = null,
    /** Off inside a sheet or a card list that already has its own margins. */
    inset: Boolean = true,
) {
    Surface(
        color = tone.copy(alpha = 0.14f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, tone.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().then(if (inset) Modifier.padding(horizontal = 16.dp, vertical = 6.dp) else Modifier),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = tone)
                if (body != null) {
                    Text(
                        body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            action?.invoke()
        }
    }
}

/** A small coloured square used as a state marker in dense lists. */
@Composable
fun Dot(color: Color, size: Int = 8) {
    Box(
        Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(50))
            .background(color),
    )
}

@Composable
fun OneLine(
    text: String,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    Text(text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
}
