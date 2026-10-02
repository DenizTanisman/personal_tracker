package com.tanisman.tracker.ui.money

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tanisman.tracker.core.Forecast
import com.tanisman.tracker.data.repo.ConfigRepository
import com.tanisman.tracker.data.repo.MoneyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Nakit akışı (D-087): the balance day by day, and the day it gets thin.
 *
 * The everyday spending assumed for each day is a choice on the screen, not a
 * setting, because the three answers are three different questions: at the
 * pace of the last month, at the most the daily limit allows, or with nothing
 * but the plans.
 */
@HiltViewModel
class ForecastViewModel @Inject constructor(
    private val money: MoneyRepository,
    private val config: ConfigRepository,
) : ViewModel() {

    enum class Pace { AVERAGE, CAP, NONE }

    data class State(
        val today: LocalDate = LocalDate.now(),
        val days: Int = 30,
        val pace: Pace = Pace.AVERAGE,
        /** Last month's everyday spending, per day. */
        val average: Long = 0,
        /** Today's daily limit (D10). */
        val cap: Long = 0,
        val forecast: Forecast? = null,
        val flows: List<MoneyRepository.PlannedFlow> = emptyList(),
        val floor: Long = 0,
        val loading: Boolean = true,
    ) {
        val perDay: Long
            get() = when (pace) {
                Pace.AVERAGE -> average
                Pace.CAP -> cap
                Pace.NONE -> 0L
            }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        load()
    }

    fun setDays(days: Int) {
        _state.update { it.copy(days = days) }
        load()
    }

    fun setPace(pace: Pace) {
        _state.update { it.copy(pace = pace) }
        load()
    }

    fun setFloor(minor: Long) {
        viewModelScope.launch {
            money.setLowBalanceWarn(minor)
            load()
        }
    }

    private fun load() {
        viewModelScope.launch {
            val today = LocalDate.now()
            // Two months of rules on the calendar, so a 60-day forecast is not
            // missing the second rent.
            money.materialiseRecurring(today)
            val average = money.spendingPace(today)
            val cap = money.state(today).dailyCap.coerceAtLeast(0L)
            val current = _state.value.copy(average = average, cap = cap)
            val forecast = money.forecast(current.days, current.perDay, today)
            _state.value = current.copy(
                today = today,
                forecast = forecast,
                flows = money.upcomingFlows(today, today.plusDays(current.days.toLong())),
                floor = config.current().lowBalanceWarnMinor,
                loading = false,
            )
        }
    }
}
