package com.tanisman.tracker.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * A scrolling wheel, the way a slot reel picks a symbol.
 *
 * For **words**. A dropdown is right for a number — five months is five months
 * whichever way you look at it — but a list of categories or topics is
 * something you flick through, and a wheel that keeps the neighbours visible
 * lets you find the one you want without reading every row.
 *
 * Ordering is by use, most-used first, and that is the point of the shape: the
 * one you reach for most is already under the marker when the wheel opens, so
 * the common case costs no scrolling at all.
 *
 * Three rows are visible. Five is a slot machine and takes a third of a sheet;
 * one is a dropdown wearing a costume. Three shows what is either side of the
 * choice, which is the only thing a wheel gives you over a menu.
 */
@Composable
fun <T> WheelPicker(
    label: String,
    options: List<T>,
    selected: T?,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return

    val rowHeight = 40.dp
    val startIndex = options.indexOf(selected).coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
    val fling = rememberSnapFlingBehavior(lazyListState = listState)

    // The row under the marker is whichever one the list has settled on. Read
    // from the list rather than tracked separately, so a fling and a tap end up
    // in the same place.
    val centred by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2f - middle) }?.index
                ?: 0
        }
    }

    val current = rememberUpdatedState(selected)
    LaunchedEffect(listState, options) {
        snapshotFlow { listState.isScrollInProgress to centred }
            .collect { (scrolling, index) ->
                // Only when it has come to rest: reporting every row the wheel
                // passes would file the capture under whatever flew by.
                //
                // And only when it is a different answer. The wheel settles the
                // moment it appears, and re-reporting what was already chosen
                // looks like a choice being made — which in the folder picker
                // meant opening a note and having its subfolder quietly cleared.
                if (!scrolling) {
                    options.getOrNull(index)
                        ?.takeIf { it != current.value }
                        ?.let(onSelect)
                }
            }
    }

    Box(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            Modifier
                .padding(top = 20.dp)
                .fillMaxWidth()
                .height(rowHeight * 3)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            // The marker: a band across the middle row, so it is obvious which
            // one the wheel is on without having to infer it from the fade.
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(rowHeight)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface),
            )
            LazyColumn(
                state = listState,
                flingBehavior = fling,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top,
                // One row of padding top and bottom, so the first and last
                // options can reach the middle.
                contentPadding = PaddingValues(vertical = rowHeight),
                modifier = Modifier.fillMaxWidth().height(rowHeight * 3),
            ) {
                items(options.size) { index ->
                    val isCentre = index == centred
                    Box(
                        Modifier.fillMaxWidth().height(rowHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            optionLabel(options[index]),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            style = if (isCentre) {
                                MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                )
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            color = MaterialTheme.colorScheme.onSurface,
                            // The neighbours recede rather than disappearing:
                            // they are the reason to use a wheel at all.
                            modifier = Modifier
                                .padding(horizontal = 16.dp)
                                .alpha(if (isCentre) 1f else 0.45f),
                        )
                    }
                }
            }
        }
    }
}
