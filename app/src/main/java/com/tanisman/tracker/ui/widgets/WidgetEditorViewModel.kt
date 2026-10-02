package com.tanisman.tracker.ui.widgets

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.db.entity.WidgetCategoryEntity
import com.tanisman.tracker.data.db.entity.WidgetSectionEntity
import com.tanisman.tracker.data.log.Ulid
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.WidgetLayoutRepository
import com.tanisman.tracker.widget.hub.HubLayout
import com.tanisman.tracker.widget.hub.SectionType
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The widget editor (contract §7).
 *
 * Reorder, split and merge are the same gesture with three drop targets, and
 * all three are list edits — which is why they are all one undo step deep: the
 * previous section order is kept for exactly one operation, and that is enough
 * to take back a drop that landed in the wrong place.
 *
 * Merge and split happen **here, in the app**, never on the launcher grid. The
 * home screen belongs to the launcher: a widget dropped on another widget is
 * not an event this app can see (§2).
 */
@HiltViewModel
class WidgetEditorViewModel @Inject constructor(
    private val layouts: WidgetLayoutRepository,
    private val config: ConfigRepository,
    private val widgets: com.tanisman.tracker.widget.WidgetRefresher,
    @dagger.hilt.android.qualifiers.ApplicationContext
    private val context: android.content.Context,
) : ViewModel() {

    data class State(
        val layouts: List<WidgetLayoutRepository.Layout> = emptyList(),
        val categories: List<WidgetCategoryEntity> = emptyList(),
        val hiddenApps: List<String> = emptyList(),
        val canUndo: Boolean = false,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** One step, which is what the contract specifies and what a drop needs. */
    private var undo: (suspend () -> Unit)? = null

    init { reload() }

    /**
     * Reload the editor, and redraw what is on the home screen.
     *
     * The redraw is the part that is easy to forget and impossible to notice
     * from inside the app: every edit here lands in the log and in Room
     * immediately, but the launcher keeps drawing the last `RemoteViews` it was
     * given until something tells it otherwise. Without this, a user reorders
     * or merges, looks at their home screen, and sees nothing happen — the edit
     * worked and the screen lied about it.
     */
    fun reload() {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    layouts = layouts.all(),
                    categories = layouts.categoriesOnce(),
                    hiddenApps = config.current().widgetHiddenApps,
                    canUndo = undo != null,
                )
            }
            runCatching { widgets.refreshAll(context) }
        }
    }

    fun addLayout(name: String) {
        viewModelScope.launch {
            layouts.save(name = name, sections = emptyList(), order = layouts.all().size)
            reload()
        }
    }

    fun addSection(layoutId: String, type: SectionType) {
        viewModelScope.launch {
            val layout = layouts.layout(layoutId) ?: return@launch
            rememberUndo(layout)
            layouts.save(
                id = layout.entity.id,
                name = layout.entity.name,
                appWidgetId = layout.entity.appWidgetId,
                order = layout.entity.order,
                sections = layout.sections + WidgetSectionEntity(
                    id = Ulid.generate(),
                    layoutId = layoutId,
                    type = type.wire,
                    weight = 2,
                    order = layout.sections.size,
                ),
            )
            reload()
        }
    }

    fun move(layoutId: String, sectionId: String, delta: Int) {
        viewModelScope.launch {
            val layout = layouts.layout(layoutId) ?: return@launch
            val ordered = layout.forLayout.sortedBy { it.order }
            val from = ordered.indexOfFirst { it.id == sectionId }
            if (from < 0) return@launch
            rememberUndo(layout)
            val reordered = HubLayout.reorder(ordered, sectionId, from + delta)
            val byId = layout.sections.associateBy { it.id }
            layouts.save(
                id = layout.entity.id,
                name = layout.entity.name,
                appWidgetId = layout.entity.appWidgetId,
                order = layout.entity.order,
                sections = reordered.mapNotNull { byId[it.id] },
            )
            reload()
        }
    }

    fun setWeight(layoutId: String, sectionId: String, weight: Int) {
        viewModelScope.launch {
            val layout = layouts.layout(layoutId) ?: return@launch
            rememberUndo(layout)
            layouts.save(
                id = layout.entity.id,
                name = layout.entity.name,
                appWidgetId = layout.entity.appWidgetId,
                order = layout.entity.order,
                sections = layout.sections.map {
                    if (it.id == sectionId) {
                        it.copy(weight = weight.coerceIn(HubLayout.MIN_WEIGHT, HubLayout.MAX_WEIGHT))
                    } else {
                        it
                    }
                },
            )
            reload()
        }
    }

    fun removeSection(layoutId: String, sectionId: String) {
        viewModelScope.launch {
            val layout = layouts.layout(layoutId) ?: return@launch
            rememberUndo(layout)
            layouts.save(
                id = layout.entity.id,
                name = layout.entity.name,
                appWidgetId = layout.entity.appWidgetId,
                order = layout.entity.order,
                sections = layout.sections.filterNot { it.id == sectionId },
            )
            reload()
        }
    }

    /** Detach a section into a widget of its own. */
    fun split(layoutId: String, sectionId: String) {
        viewModelScope.launch {
            val layout = layouts.layout(layoutId) ?: return@launch
            if (!HubLayout.canSplit(layout.forLayout)) {
                _state.update { it.copy(message = "Tek bölümlü widget zaten kendi başına") }
                return@launch
            }
            rememberUndo(layout)
            val created = layouts.splitSection(layoutId, sectionId)
            _state.update {
                it.copy(message = if (created == null) "Ayrılamadı" else "Bölüm ayrıldı")
            }
            reload()
        }
    }

    fun mergeInto(sectionId: String, targetLayoutId: String) {
        viewModelScope.launch {
            layouts.mergeSection(sectionId, targetLayoutId, index = Int.MAX_VALUE)
            undo = null
            _state.update { it.copy(message = "Bölüm taşındı") }
            reload()
        }
    }

    fun mergeLayout(sourceId: String, targetId: String) {
        viewModelScope.launch {
            layouts.mergeLayout(sourceId, targetId)
            undo = null
            _state.update { it.copy(message = "Widget birleştirildi") }
            reload()
        }
    }

    fun deleteLayout(id: String) {
        viewModelScope.launch {
            layouts.delete(id)
            undo = null
            reload()
        }
    }

    fun undo() {
        val action = undo ?: return
        viewModelScope.launch {
            action()
            undo = null
            _state.update { it.copy(message = "Geri alındı") }
            reload()
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    /**
     * Keep the previous section list for one step.
     *
     * The list, not the operation: replaying a move in reverse would have to
     * know what the move was, and a list simply is what it was.
     */
    private fun rememberUndo(layout: WidgetLayoutRepository.Layout) {
        val entity = layout.entity
        val before = layout.sections
        undo = {
            layouts.save(
                id = entity.id,
                name = entity.name,
                appWidgetId = entity.appWidgetId,
                order = entity.order,
                sections = before,
            )
        }
    }

    // ------------------------------------------------------------ categories

    fun saveCategory(id: String?, title: String, packages: List<String>) {
        viewModelScope.launch {
            layouts.setCategory(
                id = id ?: Ulid.generate(),
                title = title,
                iconPath = null,
                packages = packages,
                order = layouts.categoriesOnce().size,
            )
            reload()
        }
    }

    fun deleteCategory(id: String) {
        viewModelScope.launch {
            layouts.deleteCategory(id)
            reload()
        }
    }

    /** Take an app out of the row; the removal lapses on its own (§6.2). */
    fun hideApp(packageName: String) {
        viewModelScope.launch {
            val cfg = config.current()
            config.save(cfg.copy(widgetHiddenApps = (cfg.widgetHiddenApps + packageName).distinct()))
            reload()
        }
    }

    fun unhideApp(packageName: String) {
        viewModelScope.launch {
            val cfg = config.current()
            config.save(cfg.copy(widgetHiddenApps = cfg.widgetHiddenApps - packageName))
            reload()
        }
    }
}
