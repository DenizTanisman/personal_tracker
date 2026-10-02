package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.db.entity.StatementEntity
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.ui.common.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Ekstre (D-090): read a bank statement, show what it would change, and only
 * then change it.
 */
@HiltViewModel
class StatementViewModel @Inject constructor(
    private val money: MoneyRepository,
) : ViewModel() {

    data class State(
        val preview: MoneyRepository.StatementPreview? = null,
        /** One per planned payment the bank says was paid. */
        val confirm: List<Boolean> = emptyList(),
        /** One per line to add; null leaves the line out. */
        val categories: List<String?> = emptyList(),
        val correct: Boolean = false,
        val working: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    val history: StateFlow<List<StatementEntity>> = money.statements()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val categories: StateFlow<List<String>> = money.categories()
        .map { rows -> rows.map { it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun clearMessage() {
        _message.value = null
    }

    /**
     * A file as it came off the disk. UTF-8 when it is valid UTF-8; otherwise
     * Windows-1254, which is what Turkish banks' Excel exports are.
     */
    fun loadBytes(bytes: ByteArray) {
        val utf8 = runCatching {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrNull()
        load(utf8 ?: String(bytes, charset("windows-1254")))
    }

    fun load(text: String) {
        viewModelScope.launch {
            _state.update { it.copy(working = true) }
            money.previewStatement(text).fold(
                { p ->
                    _state.value = State(
                        preview = p,
                        confirm = p.plan.paid.map { true },
                        categories = p.guesses,
                    )
                    if (p.parsed.skipped.isNotEmpty()) _message.value = "${p.parsed.skipped.size} satır okunamadı"
                },
                {
                    _state.update { s -> s.copy(working = false) }
                    _message.value = it.message
                },
            )
        }
    }

    fun setConfirm(index: Int, on: Boolean) = _state.update { s ->
        s.copy(confirm = s.confirm.toMutableList().also { it[index] = on })
    }

    fun setCategory(index: Int, category: String?) = _state.update { s ->
        s.copy(categories = s.categories.toMutableList().also { it[index] = category })
    }

    fun setCorrect(on: Boolean) = _state.update { it.copy(correct = on) }

    fun discard() {
        _state.value = State()
    }

    fun apply() {
        val s = _state.value
        val preview = s.preview ?: return
        viewModelScope.launch {
            _state.update { it.copy(working = true) }
            money.applyStatement(preview, s.confirm, s.categories, s.correct).fold(
                { r ->
                    _message.value = "Mutabakat tamam · ${r.added} eklendi · ${r.confirmed} onaylandı" +
                        (r.corrected?.let { " · fark ${Money.format(it)} düzeltildi" } ?: "")
                    _state.value = State()
                },
                {
                    _message.value = it.message
                    _state.update { st -> st.copy(working = false) }
                },
            )
        }
    }
}
