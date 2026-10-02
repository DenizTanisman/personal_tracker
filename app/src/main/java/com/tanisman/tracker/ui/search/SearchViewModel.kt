package com.tanisman.tracker.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.db.entity.ItemEntity
import com.tanisman.tracker.data.repo.SearchRepository
import com.tanisman.tracker.data.search.Snippet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val search: SearchRepository,
) : ViewModel() {

    data class State(
        val query: String = "",
        val results: SearchRepository.Results? = null,
        val emptyState: SearchRepository.EmptyState? = null,
        val searching: Boolean = false,
        /** Rows already opened in the result sheet, dimmed on return (C11). */
        val viewed: Set<String> = emptySet(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val queryFlow = MutableStateFlow("")

    init {
        viewModelScope.launch {
            _state.update { it.copy(emptyState = search.emptyState()) }
        }
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            queryFlow
                // The keyword pass is meant to feel instant, so the debounce is
                // short enough not to be felt and long enough to skip the
                // intermediate states of a word being typed.
                .debounce(120)
                .distinctUntilChanged()
                .collectLatest { q ->
                    if (q.isBlank()) {
                        _state.update { it.copy(results = null, searching = false) }
                        return@collectLatest
                    }
                    _state.update { it.copy(searching = true) }
                    // Two publications, not one. The keyword group is on screen
                    // while the semantic pass is still scoring vectors, so the
                    // second pass can only ever *add* to what is shown — it can
                    // never delay it (C10).
                    val keyword = search.keyword(q)
                    _state.update { it.copy(results = keyword) }
                    val full = search.withSemantic(keyword)
                    _state.update { it.copy(results = full, searching = false) }
                }
        }
    }

    fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        queryFlow.value = q
    }

    fun clear() = setQuery("")

    /**
     * Mark a result as seen — in this session only, and nowhere else.
     *
     * It used to write `item_touched`, on the reasoning that opening a result
     * is engagement. It is not. The sheet's arrows page through the whole
     * result list, so glancing at fifty rows reset the decay clock on fifty
     * items, and decay exists precisely to demote what has stopped being acted
     * on (C9). Reading a summary is not a decision; the storage sheet has a
     * "Dokundum" button for when there really was one.
     */
    fun markViewed(item: ItemEntity) {
        _state.update { it.copy(viewed = it.viewed + item.id) }
    }

    /**
     * The line of context for one row (ÜR-06).
     *
     * Computed on demand rather than stored with the result: a snippet is a
     * function of the row and the query, both of which are already here, and
     * keeping a copy per row would mean invalidating it every keystroke.
     */
    fun snippet(item: ItemEntity): Snippet? {
        val results = _state.value.results ?: return null
        return search.snippetFor(item, results.terms)
    }

    /** The flattened list the result sheet pages through with n / N. */
    fun ordered(): List<ItemEntity> {
        val r = _state.value.results ?: return emptyList()
        return r.keyword + r.semantic.map { it.item }
    }
}
