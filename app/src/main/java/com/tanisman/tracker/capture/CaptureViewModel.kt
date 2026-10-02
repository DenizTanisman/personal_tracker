package com.tanisman.tracker.capture

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.ItemRepository
import com.tanisman.tracker.data.repo.LinkRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class CaptureViewModel @Inject constructor(
    private val items: ItemRepository,
    private val db: TrackerDatabase,
    private val links: LinkRepository,
) : ViewModel() {

    data class State(
        val url: String? = null,
        val prefilledWhy: String = "",
        val saving: Boolean = false,
        val error: String? = null,
        /** Existing folders, most used first. */
        val topics: List<String> = emptyList(),
        /** Sub-folders, by folder. */
        val subtopics: Map<String, List<String>> = emptyMap(),
        /** The app the share came from, pre-filling "kimden / nereden". */
        val sharedFrom: String? = null,
        /** A shared image already copied into app storage, if one arrived. */
        val attachment: String? = null,
        /**
         * The same link, saved before (ÜR-11).
         *
         * Shown rather than blocked: saving it twice is sometimes right, and
         * what is worth seeing is the reason you kept it last time — which is
         * usually the reason you are keeping it now.
         */
        val alreadySaved: ItemEntity? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _saved = MutableSharedFlow<Boolean>(replay = 0)
    val saved: SharedFlow<Boolean> = _saved.asSharedFlow()

    fun start(payload: SharedPayload, sharedFrom: String? = null) {
        _state.update {
            it.copy(
                url = payload.url,
                prefilledWhy = payload.why,
                sharedFrom = sharedFrom,
                attachment = payload.attachment,
            )
        }
        viewModelScope.launch {
            val existing = runCatching { links.existingWithUrl(payload.url) }.getOrNull()
            _state.update { it.copy(alreadySaved = existing) }
        }
        viewModelScope.launch {
            val topics = runCatching { db.topics().byFrequencyOnce().map { t -> t.name } }
                .getOrDefault(emptyList())
            val subs = topics.associateWith { name ->
                runCatching { db.topics().subtopicsOf(name).map { s -> s.name } }
                    .getOrDefault(emptyList())
            }
            _state.update { it.copy(topics = topics, subtopics = subs) }
        }
    }

    fun save(why: String, details: CaptureDetails = CaptureDetails()) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val url = _state.value.url?.takeIf { details.keepLink }
            // The image is recorded as a line in the note rather than a field
            // of its own: the body is already the place for what the item is,
            // and a path there survives every screen that renders a note.
            val attachmentNote = _state.value.attachment?.let { SharedImage.noteLine(it) }
            val result = items.capture(
                // A dropped link makes this a note: there is nothing left to
                // fetch, and calling it a link would send the enricher after a
                // page the user just said they did not need.
                kind = if (url != null) "link" else "note",
                url = url,
                why = why,
                note = attachmentNote,
                from = details.from,
                topic = details.topic,
                subtopic = details.subtopic,
                priority = details.priority,
                expiry = details.expiry,
            )
            result.fold(
                onSuccess = { id ->
                    // An item that already has an outcome and a priority has
                    // been decided. Writing the triage event here keeps it out
                    // of a queue whose only question it can already answer.
                    if (details.decided) {
                        items.triage(
                            id = id,
                            outcome = details.outcome!!,
                            topic = details.topic,
                            subtopic = details.subtopic,
                            priority = details.priority!!,
                            expiry = details.expiry,
                            keepLink = details.keepLink,
                        )
                    }
                    _saved.emit(true)
                },
                onFailure = { t ->
                    _state.update {
                        it.copy(saving = false, error = t.message ?: "Kaydedilemedi")
                    }
                },
            )
        }
    }
}
