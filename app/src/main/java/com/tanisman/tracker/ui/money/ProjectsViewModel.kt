package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.data.repo.MoneyRepository
import com.tanisman.tracker.ui.common.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Projeler (D-089): a tag with a budget, and what it has cost so far. */
@HiltViewModel
class ProjectsViewModel @Inject constructor(
    private val money: MoneyRepository,
) : ViewModel() {

    data class State(
        val reports: List<MoneyRepository.ProjectReport> = emptyList(),
        /** Tags that are not a project, with what they cost. */
        val tags: List<MoneyRepository.TagTotal> = emptyList(),
        val open: MoneyRepository.ProjectReport? = null,
        val loading: Boolean = true,
    ) {
        val running: List<MoneyRepository.ProjectReport> get() = reports.filter { it.project.closedAt == null }
        val closed: List<MoneyRepository.ProjectReport> get() = reports.filter { it.project.closedAt != null }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch { money.projects().collect { load() } }
        viewModelScope.launch { money.ledgerChanges().collect { load() } }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun create(name: String, budget: Long, endsOn: LocalDate?) {
        viewModelScope.launch {
            _message.value = money.setProject(name, budget, endsOn)
                .fold({ "Proje açıldı · kayıtları #$it ile etiketle" }, { it.message })
        }
    }

    fun setBudget(tag: String, budget: Long) {
        val report = _state.value.reports.firstOrNull { it.project.tag == tag } ?: return
        viewModelScope.launch {
            money.setProject(report.project.name, budget, report.project.endsOn?.let(LocalDate::parse), tag)
        }
    }

    fun open(report: MoneyRepository.ProjectReport?) {
        _state.update { it.copy(open = report) }
    }

    fun close(tag: String, closed: Boolean) {
        viewModelScope.launch {
            money.closeProject(tag, closed).fold(
                { r ->
                    _message.value = if (closed) {
                        "Kapatıldı · ${Money.format(r.spent)} harcandı" +
                            if (r.project.budget > 0) " (${if (r.left >= 0) "${Money.format(r.left)} arttı" else "${Money.format(-r.left)} aşıldı"})" else ""
                    } else {
                        "Yeniden açıldı"
                    }
                },
                { _message.value = it.message },
            )
        }
    }

    private suspend fun load() {
        val projects = money.projects().first()
        val reports = projects.mapNotNull { money.projectReport(it.tag) }
        val projectTags = projects.map { it.tag }.toSet()
        val tags = money.tagTotals().filter { it.tag !in projectTags }
        _state.update { s ->
            s.copy(
                reports = reports,
                tags = tags,
                open = s.open?.let { o -> reports.firstOrNull { it.project.tag == o.project.tag } },
                loading = false,
            )
        }
    }
}
