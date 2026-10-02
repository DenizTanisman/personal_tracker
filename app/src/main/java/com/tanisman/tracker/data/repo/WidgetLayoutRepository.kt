package com.tanisman.tracker.data.repo

import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.WidgetCategoryEntity
import com.tanisman.tracker.data.db.entity.WidgetLayoutEntity
import com.tanisman.tracker.data.db.entity.WidgetSectionEntity
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.log.Ulid
import com.tanisman.tracker.widget.hub.HubLayout
import com.tanisman.tracker.widget.hub.SectionType
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The home screen layout, as state the user owns (widget contract §4 and §7).
 *
 * Every edit writes the **whole section list**, because every edit the editor
 * makes is a change to a list: reorder, split and merge are the same gesture
 * with different drop targets, and all three are list operations. Writing the
 * list means a rebuild from the log lands on the arrangement the user last saw,
 * rather than on whatever replaying a sequence of moves produces.
 */
@Singleton
class WidgetLayoutRepository @Inject constructor(
    private val db: TrackerDatabase,
    private val log: EventLog,
    private val projector: Projector,
) {

    data class Layout(
        val entity: WidgetLayoutEntity,
        val sections: List<WidgetSectionEntity>,
    ) {
        /** The section list in the form the layout maths works on. */
        val forLayout: List<HubLayout.Section>
            get() = sections.mapNotNull { section ->
                SectionType.from(section.type)?.let {
                    HubLayout.Section(section.id, it, section.weight, section.order)
                }
            }
    }

    fun layouts(): Flow<List<WidgetLayoutEntity>> = db.widgets().layouts()
    fun categories(): Flow<List<WidgetCategoryEntity>> = db.widgets().categories()

    suspend fun categoriesOnce(): List<WidgetCategoryEntity> =
        withContext(Dispatchers.IO) { db.widgets().categoriesOnce() }

    suspend fun all(): List<Layout> = withContext(Dispatchers.IO) {
        db.widgets().layoutsOnce().map { Layout(it, db.widgets().sectionsOf(it.id)) }
    }

    suspend fun layout(id: String): Layout? = withContext(Dispatchers.IO) {
        db.widgets().layout(id)?.let { Layout(it, db.widgets().sectionsOf(it.id)) }
    }

    /** The layout placed at a slot on the grid, if the user has placed one. */
    suspend fun forWidget(appWidgetId: Int): Layout? = withContext(Dispatchers.IO) {
        db.widgets().layoutForWidget(appWidgetId)?.let { Layout(it, db.widgets().sectionsOf(it.id)) }
    }

    suspend fun save(
        id: String = Ulid.generate(),
        name: String,
        appWidgetId: Int? = null,
        order: Int = 0,
        sections: List<WidgetSectionEntity>,
    ): String {
        val event = log.append(
            EventType.WIDGET_LAYOUT_SET,
            buildJsonObject {
                put("id", id)
                put("name", name)
                appWidgetId?.let { put("appWidgetId", it) }
                put("order", order)
                putJsonArray("sections") {
                    sections.forEachIndexed { index, section ->
                        add(
                            buildJsonObject {
                                put("id", section.id)
                                put("type", section.type)
                                put("weight", section.weight.coerceIn(HubLayout.MIN_WEIGHT, HubLayout.MAX_WEIGHT))
                                put("order", index)
                                put("page", section.page)
                                put("config", section.config)
                            },
                        )
                    }
                }
            },
        )
        projector.applyLive(event)
        return id
    }

    suspend fun delete(id: String) {
        val event = log.append(
            EventType.WIDGET_LAYOUT_DELETED,
            buildJsonObject { put("id", id) },
        )
        projector.applyLive(event)
    }

    /**
     * Detach a section into a layout of its own (contract §7).
     *
     * @return the id of the new layout, or null when there was nothing to
     *   detach — a layout holding one section is already its own layout
     */
    suspend fun splitSection(layoutId: String, sectionId: String): String? {
        val source = layout(layoutId) ?: return null
        if (!HubLayout.canSplit(source.forLayout)) return null
        val taken = source.sections.firstOrNull { it.id == sectionId } ?: return null
        val left = source.sections.filterNot { it.id == sectionId }

        save(
            id = source.entity.id,
            name = source.entity.name,
            appWidgetId = source.entity.appWidgetId,
            order = source.entity.order,
            sections = left,
        )
        val newId = Ulid.generate()
        save(
            id = newId,
            name = SectionType.from(taken.type)?.label ?: source.entity.name,
            appWidgetId = null,
            order = source.entity.order + 1,
            sections = listOf(taken.copy(layoutId = newId, order = 0)),
        )
        return newId
    }

    /**
     * Move a section into another layout at [index].
     *
     * A source left with no sections is deleted in the same run: an empty
     * layout is a widget that draws nothing, and leaving one behind means the
     * user has to find and remove it themselves.
     */
    suspend fun mergeSection(sectionId: String, targetLayoutId: String, index: Int) {
        val all = all()
        val source = all.firstOrNull { l -> l.sections.any { it.id == sectionId } } ?: return
        val target = all.firstOrNull { it.entity.id == targetLayoutId } ?: return
        if (source.entity.id == targetLayoutId) return
        val moving = source.sections.first { it.id == sectionId }

        val left = source.sections.filterNot { it.id == sectionId }
        if (left.isEmpty()) {
            delete(source.entity.id)
        } else {
            save(
                id = source.entity.id,
                name = source.entity.name,
                appWidgetId = source.entity.appWidgetId,
                order = source.entity.order,
                sections = left,
            )
        }

        val merged = target.sections.toMutableList()
        merged.add(index.coerceIn(0, merged.size), moving.copy(layoutId = targetLayoutId))
        save(
            id = target.entity.id,
            name = target.entity.name,
            appWidgetId = target.entity.appWidgetId,
            order = target.entity.order,
            sections = merged,
        )
    }

    /** Move every section of one layout into another, and delete the source. */
    suspend fun mergeLayout(sourceLayoutId: String, targetLayoutId: String) {
        val source = layout(sourceLayoutId) ?: return
        val target = layout(targetLayoutId) ?: return
        if (sourceLayoutId == targetLayoutId) return
        save(
            id = target.entity.id,
            name = target.entity.name,
            appWidgetId = target.entity.appWidgetId,
            order = target.entity.order,
            sections = target.sections + source.sections.map { it.copy(layoutId = targetLayoutId) },
        )
        delete(sourceLayoutId)
    }

    /**
     * Give a freshly placed widget something to show.
     *
     * A widget dropped on the grid has no layout. Drawing an empty rectangle
     * and waiting for the user to find the editor is how a widget gets removed
     * ten seconds after it is added, so it is handed a starting arrangement it
     * can be edited away from.
     *
     * An unplaced layout the user already built is claimed in preference to
     * making a new one: building a layout in the editor and then placing a
     * widget is the obvious order to do it in, and creating a second default
     * would leave them with the wrong one on screen.
     */
    suspend fun claimDefault(appWidgetId: Int): Layout? {
        if (appWidgetId == INVALID_APP_WIDGET_ID) return null
        val unplaced = all().firstOrNull { it.entity.appWidgetId == null }
        if (unplaced != null) {
            save(
                id = unplaced.entity.id,
                name = unplaced.entity.name,
                appWidgetId = appWidgetId,
                order = unplaced.entity.order,
                sections = unplaced.sections,
            )
            return layout(unplaced.entity.id)
        }
        val id = Ulid.generate()
        save(
            id = id,
            name = "Ana ekran",
            appWidgetId = appWidgetId,
            order = all().size,
            sections = DEFAULT_SECTIONS.mapIndexed { index, (type, weight) ->
                WidgetSectionEntity(
                    id = Ulid.generate(),
                    layoutId = id,
                    type = type.wire,
                    weight = weight,
                    order = index,
                )
            },
        )
        return layout(id)
    }

    suspend fun setCategory(
        id: String = Ulid.generate(),
        title: String,
        iconPath: String?,
        packages: List<String>,
        order: Int = 0,
    ): String {
        val event = log.append(
            EventType.WIDGET_CATEGORY_SET,
            buildJsonObject {
                put("id", id)
                put("title", title)
                iconPath?.let { put("iconPath", it) }
                put("order", order)
                putJsonArray("packages") { packages.forEach { add(it) } }
            },
        )
        projector.applyLive(event)
        return id
    }

    suspend fun deleteCategory(id: String) {
        val event = log.append(
            EventType.WIDGET_CATEGORY_DELETED,
            buildJsonObject { put("id", id) },
        )
        projector.applyLive(event)
    }

    private companion object {
        const val INVALID_APP_WIDGET_ID = 0

        /**
         * What a new widget starts as: the time and the day.
         *
         * Deliberately short. A starting layout with eight sections is a wall
         * the user has to dismantle; two is something they add to.
         */
        val DEFAULT_SECTIONS = listOf(
            SectionType.INFO to 2,
            SectionType.DAY_PLAN to 4,
        )
    }
}
