package com.tanisman.tracker.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The home screen layer's own state (widget contract §4).
 *
 * One container widget hosts every home screen surface; quarter charts, the day
 * plan, the app row and the rest are **sections** inside it rather than
 * separate providers. A layout is what one instance on the launcher grid holds,
 * and its section list is the vertical order on screen.
 *
 * **Fed from the event log, not written here directly.** The contract calls
 * Room the canonical state; in this app Room is a cache that is dropped and
 * replayed on every schema bump (M0.5), so a layout that lived only here would
 * be erased the next time an unrelated table changed. The renderer still reads
 * Room, which is what the contract is actually asking for.
 */
@Entity(tableName = "widget_layouts")
data class WidgetLayoutEntity(
    @PrimaryKey val id: String,
    /**
     * The launcher's id for this instance, or null while the layout exists in
     * the editor but has not been placed on the grid.
     */
    @ColumnInfo(name = "app_widget_id") val appWidgetId: Int? = null,
    val name: String,
    /** Order in the editor's list. The grid decides where it actually sits. */
    val order: Int = 0,
)

/**
 * One section inside a layout.
 *
 * [weight] is in rows, not pixels: the widget derives heights from whatever
 * space the launcher gives it (contract §5), so a section leaving the layout
 * makes the rest close the gap by recalculation rather than by animation code.
 */
@Entity(
    tableName = "widget_sections",
    foreignKeys = [
        ForeignKey(
            entity = WidgetLayoutEntity::class,
            parentColumns = ["id"],
            childColumns = ["layout_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("layout_id")],
)
data class WidgetSectionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "layout_id") val layoutId: String,
    /** One of [com.tanisman.tracker.widget.hub.SectionType]. */
    val type: String,
    /** 1..6, in rows. */
    val weight: Int,
    val order: Int,
    /** Which page of the section is showing; paging is by tap, not by swipe. */
    val page: Int = 0,
    /** Type-specific settings, as JSON. */
    val config: String = "{}",
)

/**
 * A folder of apps behind one tile.
 *
 * The icon is a path into app-private storage rather than a `content://` URI:
 * the Photo Picker gives one-shot access, and holding a media permission for
 * the life of the app to keep showing a tile the user chose once is a standing
 * grant for a single decision (contract §8).
 */
@Entity(tableName = "widget_categories")
data class WidgetCategoryEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "icon_path") val iconPath: String?,
    /** Package names, comma-separated, in the order they appear in the folder. */
    val packages: String,
    val order: Int = 0,
) {
    val packageList: List<String>
        get() = packages.split(",").map { it.trim() }.filter { it.isNotEmpty() }
}
