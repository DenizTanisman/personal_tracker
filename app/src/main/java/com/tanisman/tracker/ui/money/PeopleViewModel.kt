package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.data.repo.MoneyRepository.PersonMove
import com.tanisman.tracker.ui.common.Dates
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Kişiler (D-088): who owes whom, and the moves that settle it. */
@HiltViewModel
class PeopleViewModel @Inject constructor(
    private val money: MoneyRepository,
) : ViewModel() {

    data class State(
        val people: List<MoneyRepository.Person> = emptyList(),
        val categories: List<String> = emptyList(),
        val open: MoneyRepository.Person? = null,
        val history: List<MoneyRepository.PersonLine> = emptyList(),
        val loading: Boolean = true,
    ) {
        val owedToMe: Long get() = people.filter { it.balance > 0 }.sumOf { it.balance }
        val iOwe: Long get() = people.filter { it.balance < 0 }.sumOf { -it.balance }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            money.categories().collect { rows ->
                _state.update { s -> s.copy(categories = rows.filter { it.direction != "in" }.map { it.name }) }
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun add(name: String) {
        viewModelScope.launch {
            money.addPerson(name).onFailure { _message.value = it.message }
            load()
        }
    }

    fun open(person: MoneyRepository.Person?) {
        _state.update { it.copy(open = person, history = emptyList()) }
        if (person != null) viewModelScope.launch {
            _state.update { it.copy(history = money.personHistory(person.id)) }
        }
    }

    fun move(move: PersonMove, amount: Long, date: LocalDate) {
        val person = _state.value.open ?: return
        viewModelScope.launch {
            _message.value = money.personMove(person.id, move, amount, date).fold(
                { if (date > LocalDate.now()) "Planlandı · ${Dates.ddmm(date)}" else "Kaydedildi" },
                { it.message },
            )
            load()
        }
    }

    fun share(total: Long, theirShare: Long, category: String, iPaid: Boolean, date: LocalDate) {
        val person = _state.value.open ?: return
        viewModelScope.launch {
            _message.value = money.shareBill(person.id, total, theirShare, category, iPaid, date)
                .fold({ "Paylaşıldı" }, { it.message })
            load()
        }
    }

    fun settle() {
        val person = _state.value.open ?: return
        viewModelScope.launch {
            _message.value = money.settlePerson(person.id).fold({ "Hesap kapatıldı" }, { it.message })
            load()
        }
    }

    private fun load() {
        viewModelScope.launch {
            val people = money.people()
            val open = _state.value.open?.let { o -> people.firstOrNull { it.id == o.id } }
            _state.update {
                it.copy(
                    people = people,
                    open = open,
                    history = open?.let { p -> money.personHistory(p.id) } ?: emptyList(),
                    loading = false,
                )
            }
        }
    }
}
