package com.tanisman.tracker.widget.hub

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.tanisman.tracker.widget.ChartMath
import com.tanisman.tracker.widget.WidgetColors
import com.tanisman.tracker.widget.entry
import com.tanisman.tracker.widget.sp

/**
 * The container widget (widget contract §1 and §3).
 *
 * One provider hosts every home screen surface. Quarter charts, the day plan,
 * the app row and the rest are **sections** inside this, not widgets of their
 * own — which is what lets them be reordered, split apart and merged back
 * together without the launcher being involved.
 *
 * It draws and routes taps. It holds no business logic: everything on screen is
 * loaded in [provideGlance]'s suspending half and handed to the renderer, the
 * same rule the four older widgets follow.
 *
 * `SizeMode.Exact`, because the section heights are derived from the space the
 * launcher actually gives (§5). Snapping to canned sizes would make a weight of
 * 2 mean different things on different launchers.
 */
class HubWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)

        val repository = entry(context).widgetLayouts()
        // A widget dropped on the grid has no layout yet. Rather than draw an
        // empty rectangle and wait for the user to find the editor, it is given
        // the starting arrangement and can be changed from there.
        val layout = repository.forWidget(appWidgetId)
            ?: repository.claimDefault(appWidgetId)

        val sections = layout?.forLayout.orEmpty().sortedBy { it.order }
        val data = HubData.load(context, sections)

        provideContent {
            Content(sections, data)
        }
    }

    @Composable
    private fun Content(sections: List<HubLayout.Section>, data: HubData.Loaded) {
        val size = androidx.glance.LocalSize.current
        // Padding and the gap under each section come out of the space before
        // the weights divide it, so the sum of the heights is the space that is
        // actually free rather than the space the launcher reported.
        val available = (size.height.value.toInt() - PADDING * 2 - GAP * sections.size)
            .coerceAtLeast(0)
        val heights = HubLayout.heights(sections, available)

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.Surface)
                .cornerRadius(18.dp)
                .padding(PADDING.dp),
        ) {
            if (sections.isEmpty()) {
                Text(
                    text = "Bölüm yok — uygulamadan ekle",
                    style = TextStyle(color = WidgetColors.InkFaint, fontSize = 12.sp()),
                )
                return@Column
            }
            // Grouped, because a Column holds ten children and a layout may
            // hold more sections than that once gaps are counted (D-076).
            ChartMath.inEvenGroups(sections.zip(heights)).forEach { group ->
                Column(modifier = GlanceModifier.fillMaxWidth()) {
                    group.forEach { (section, height) ->
                        SectionBinder.Render(
                            section = section,
                            heightDp = height,
                            widthDp = size.width.value.toInt(),
                            data = data,
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val PADDING = 8
        const val GAP = 4
    }
}

class HubReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HubWidget()
}
