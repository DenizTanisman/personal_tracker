package com.tanisman.tracker.ui.triage

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.*
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/**
 * The triage session (M5, flows C6/C7).
 *
 * One item at a time, queued by expiry ascending so anything with a deadline is
 * decided before anything without one.
 *
 * The cursor lives in `SavedStateHandle`, so a session interrupted by process
 * death resumes where it stopped rather than restarting a three-hundred-item
 * backlog from the top.
 */
/** How many items bulk mode shows at once. */
private const val BULK_BATCH = 8

@HiltViewModel
class TriageViewModel @Inject constructor(
    private val items: ItemRepository,
    private val db: TrackerDatabase,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    data class Draft(
        val outcome: Outcome? = null,
        val keepLink: Boolean = true,
        val topic: String? = null,
        val subtopic: String? = null,
        val priority: Priority? = null,
        val expiry: LocalDate? = null,
    ) {
        /** All five decisions have to be made; nothing is defaulted silently. */
        val complete: Boolean get() = outcome != null && priority != null

        /**
         * This draft with the model's untouched suggestions removed.
         *
         * A field the user changed no longer equals the suggestion, so it
         * stays. One they never touched is only a guess about a single item.
         */
        fun dropping(suggestion: Draft): Draft = copy(
            topic = topic.takeIf { it != suggestion.topic },
            subtopic = subtopic.takeIf { it != suggestion.subtopic },
            expiry = expiry.takeIf { it != suggestion.expiry },
        )
    }

    data class State(
        val queue: List<ItemEntity> = emptyList(),
        val index: Int = 0,
        val draft: Draft = Draft(),
        val topics: List<String> = emptyList(),
        val subtopics: List<String> = emptyList(),
        val bulkMode: Boolean = false,
        val quotaPrompt: CaptureQuota.Exceeded? = null,
        val done: Boolean = false,
        /** Items rotated to the back this session, so circling is visible. */
        val skipped: Set<String> = emptySet(),
        /** Bulk mode: which of the visible items the decision will apply to. */
        val bulkSelection: Set<String> = emptySet(),
        /**
         * What enrichment proposed for the current item, kept separately so
         * bulk mode can tell a model's guess from the user's own choice.
         */
        val suggested: Draft = Draft(),
    ) {
        /**
         * The slice bulk mode shows at once.
         *
         * A three-hundred item backlog is mostly runs of near-identical links.
         * Deciding each of them separately is the same five taps three hundred
         * times; deciding a screenful at once is what makes the import
         * survivable (C7).
         */
        val bulkBatch: List<ItemEntity> get() = queue.drop(index).take(BULK_BATCH)

        /**
         * The topic chips. Frequency order (C6), with the suggested topic
         * appended if it is not already there — a suggestion that cannot be
         * seen is not a suggestion.
         */
        val topicChoices: List<String> get() =
            if (draft.topic != null && draft.topic !in topics) topics + draft.topic else topics

        val current: ItemEntity? get() = queue.getOrNull(index)
        val remaining: Int get() = (queue.size - index).coerceAtLeast(0)
        /** True when this item has already come round once without a decision. */
        val currentWasSkipped: Boolean get() = current?.id in skipped
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val queue = db.items().pendingTriageBatch(QUEUE_LIMIT)
        val topics = db.topics().byFrequencyOnce().map { it.name }

        // Resume by **id**, not by position. A position is an offset into a
        // queue that shrinks as items are decided, so after a process death it
        // points at whatever slid into that slot — silently skipping the item
        // the user was actually looking at. Falling back to the top is the
        // right answer when the remembered item is gone: it was decided.
        val resumeId = savedState.get<String>(KEY_CURRENT_ID)
        val index = resumeId
            ?.let { id -> queue.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: 0

        val suggestion = suggestionFor(queue.getOrNull(index))
        _state.value = State(
            queue = queue,
            index = index,
            topics = topics,
            draft = suggestion,
            suggested = suggestion,
            done = queue.isEmpty(),
        )
        rememberCursor()
        refreshSubtopics(_state.value.draft.topic)
    }

    /**
     * What enrichment proposes for one item.
     *
     * The model fills the form in and the human confirms or corrects it. Until
     * this existed, triage opened blank and then wrote its blanks back over the
     * model's answers on save — a detected deadline was found, stored, shown
     * nowhere, and silently discarded by the very step meant to confirm it.
     *
     * Anything the item carries has already passed the confidence bar; below it
     * the engine withholds the field entirely (C4), so there is nothing here to
     * second-guess.
     */
    private fun suggestionFor(item: ItemEntity?): Draft = Draft(
        topic = item?.topic,
        subtopic = item?.subtopic,
        expiry = item?.expiry?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
    )

    /**
     * The draft a newly shown item starts with: its own suggestions, under
     * anything the previous item's decision carries over in bulk mode.
     *
     * A date is never carried. Topic and priority describe a run of similar
     * items; a deadline belongs to exactly one.
     */
    private fun draftFor(item: ItemEntity?, carry: Draft?): Draft {
        val suggestion = suggestionFor(item)
        if (carry == null) return suggestion
        return Draft(
            outcome = carry.outcome,
            keepLink = carry.keepLink,
            topic = carry.topic ?: suggestion.topic,
            subtopic = if (carry.topic != null) carry.subtopic else suggestion.subtopic,
            priority = carry.priority,
            expiry = suggestion.expiry,
        )
    }

    /** Persist which item is on screen, so a process death resumes on it. */
    private fun rememberCursor() {
        savedState[KEY_CURRENT_ID] = _state.value.current?.id
    }

    fun setOutcome(outcome: Outcome) = update { it.copy(outcome = outcome) }
    fun setKeepLink(keep: Boolean) = update { it.copy(keepLink = keep) }
    fun setPriority(priority: Priority) = update { it.copy(priority = priority) }
    fun setExpiry(date: LocalDate?) = update { it.copy(expiry = date) }

    fun setTopic(topic: String?) {
        update { it.copy(topic = topic, subtopic = null) }
        viewModelScope.launch { refreshSubtopics(topic) }
    }

    fun setSubtopic(subtopic: String?) = update { it.copy(subtopic = subtopic) }

    fun toggleBulk() {
        _state.update { current ->
            val on = !current.bulkMode
            current.copy(
                bulkMode = on,
                // One item's suggested topic and date must not be stamped onto
                // the seven beside it. A value the user picked survives; one
                // the model proposed for *this* item does not.
                draft = if (on) current.draft.dropping(current.suggested) else current.draft,
                // Everything on screen is selected by default: the common case
                // is "these all go together", and unticking the odd one out is
                // less work than ticking the rest.
                bulkSelection = if (on) current.bulkBatch.mapTo(mutableSetOf()) { it.id } else emptySet(),
            )
        }
    }

    fun toggleBulkItem(id: String) {
        _state.update { current ->
            current.copy(
                bulkSelection = if (id in current.bulkSelection) {
                    current.bulkSelection - id
                } else {
                    current.bulkSelection + id
                },
            )
        }
    }

    /**
     * Apply the current draft to every selected item.
     *
     * The high-priority quota is deliberately not consulted here: a bulk run
     * that silently demoted items, or stopped halfway to ask, would be worse
     * than one that respects the decision and lets the storage list flag the
     * overflow afterwards. Bulk mode therefore refuses `high` outright.
     */
    fun commitBulk() {
        val snapshot = _state.value
        val draft = snapshot.draft
        if (!draft.complete) return
        val chosen = snapshot.bulkBatch.filter { it.id in snapshot.bulkSelection }
        if (chosen.isEmpty()) return

        viewModelScope.launch {
            for (item in chosen) {
                items.triage(
                    id = item.id,
                    outcome = draft.outcome!!,
                    topic = draft.topic,
                    subtopic = draft.subtopic,
                    priority = draft.priority!!,
                    expiry = draft.expiry,
                    keepLink = draft.keepLink,
                )
            }
            // The whole batch was decided; start the next screenful at the top.
            savedState[KEY_CURRENT_ID] = null
            load()
        }
    }

    private fun update(transform: (Draft) -> Draft) {
        _state.update { it.copy(draft = transform(it.draft)) }
    }

    private suspend fun refreshSubtopics(topic: String?) {
        val subs = topic?.let { db.topics().subtopicsOf(it).map { s -> s.name } }.orEmpty()
        _state.update { it.copy(subtopics = subs) }
    }

    /** Commit the current item and advance. */
    fun commit() {
        val snapshot = _state.value
        val item = snapshot.current ?: return
        val draft = snapshot.draft
        if (!draft.complete) return

        viewModelScope.launch {
            if (draft.priority == Priority.HIGH) {
                when (val quota = items.checkHighPriorityQuota(excludingItemId = item.id)) {
                    is CaptureQuota.Exceeded -> {
                        _state.update { it.copy(quotaPrompt = quota) }
                        return@launch
                    }
                    CaptureQuota.Fine -> Unit
                }
            }
            writeAndAdvance(item, draft)
        }
    }

    fun resolveQuota(demoteItemId: String) {
        val snapshot = _state.value
        val item = snapshot.current ?: return
        viewModelScope.launch {
            items.changePriority(demoteItemId, Priority.MEDIUM)
            _state.update { it.copy(quotaPrompt = null) }
            writeAndAdvance(item, snapshot.draft)
        }
    }

    fun dismissQuota() {
        _state.update { it.copy(quotaPrompt = null) }
    }

    private suspend fun writeAndAdvance(item: ItemEntity, draft: Draft) {
        items.triage(
            id = item.id,
            outcome = draft.outcome!!,
            topic = draft.topic,
            subtopic = draft.subtopic,
            priority = draft.priority!!,
            expiry = draft.expiry,
            keepLink = draft.keepLink,
        )
        advance(
            // In bulk mode the topic and priority carry over: a three-hundred
            // item backlog is mostly runs of similar things, and re-picking the
            // same topic three hundred times is how a session gets abandoned.
            keep = _state.value.bulkMode,
            previous = draft,
        )
    }

    /**
     * Skip moves the item to the **back of this session's queue**, not out of it.
     *
     * The plan is explicit that deferring is not a decision, and an inbox with a
     * "come back later" button is how one becomes a graveyard. But a single
     * genuinely undecidable item should not wall off a three-hundred-item
     * backlog either. Rotating it to the back settles both: nothing leaves the
     * session undecided by accident, the counter stops advancing so circling is
     * visible, and the user can still move past one awkward item.
     *
     * See DECISIONS D-018.
     */
    fun skip() {
        _state.update { current ->
            val item = current.queue.getOrNull(current.index) ?: return@update current
            if (current.queue.size <= 1) return@update current
            val rotated = current.queue.toMutableList().apply {
                removeAt(current.index)
                add(item)
            }
            val next = rotated.getOrNull(current.index)
            val suggestion = suggestionFor(next)
            current.copy(
                queue = rotated,
                draft = suggestion,
                suggested = suggestion,
                skipped = current.skipped + item.id,
            )
        }
        rememberCursor()
        viewModelScope.launch { refreshSubtopics(_state.value.draft.topic) }
    }

    private fun advance(keep: Boolean, previous: Draft) {
        _state.update { current ->
            val nextIndex = current.index + 1
            val next = current.queue.getOrNull(nextIndex)
            val suggestion = suggestionFor(next)
            current.copy(
                index = nextIndex,
                draft = draftFor(next, if (keep) previous else null),
                suggested = suggestion,
                done = nextIndex >= current.queue.size,
            )
        }
        viewModelScope.launch {
            val topic = _state.value.draft.topic
            refreshSubtopics(topic)
            rememberCursor()
            if (_state.value.done) {
                // The queue is exhausted. Anything captured while this session
                // ran is a new queue, and it starts at the top.
                savedState[KEY_CURRENT_ID] = null
                load()
            }
        }
    }

    fun addTopic(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        _state.update { it.copy(topics = (it.topics + trimmed).distinct()) }
        setTopic(trimmed)
    }

    private companion object {
        const val QUEUE_LIMIT = 300
        const val KEY_CURRENT_ID = "triage_current_id"
    }
}
