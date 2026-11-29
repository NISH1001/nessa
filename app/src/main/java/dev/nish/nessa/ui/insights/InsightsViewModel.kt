package dev.nish.nessa.ui.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.nish.nessa.data.LitterRepository
import dev.nish.nessa.data.LitterState
import dev.nish.nessa.history.HistoryStore
import dev.nish.nessa.insights.InsightsModel
import dev.nish.nessa.insights.Range
import dev.nish.nessa.insights.buildInsights
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.ZoneId

/** Recomputes the insights whenever the history, the range, the robot or the time of day changes. */
class InsightsViewModel(store: HistoryStore, litter: LitterRepository, whiskerWeight: Flow<Double?>) : ViewModel() {
    private val _range = MutableStateFlow(Range.Month)
    val range: StateFlow<Range> = _range

    fun setRange(r: Range) { _range.value = r }

    /** Ticks every few minutes so "today" rolls over and "last 24 h" stays true. */
    private val clock = flow {
        while (true) {
            emit(Instant.now())
            delay(5 * 60_000L)
        }
    }

    /** Only the parts of the robot that insights use, so a status refresh doesn't recompute everything. */
    private val robotFacts = litter.state.map { state ->
        val robot = (state as? LitterState.Ready)?.robot
        val zone = robot?.let(LitterRepository::zoneOf) ?: ZoneId.systemDefault()
        zone to LitterRepository.parseInstant(robot?.nextFilterReplacementDate)?.atZone(zone)?.toLocalDate()
    }.distinctUntilChanged()

    private val rangeAndWeight = combine(_range, whiskerWeight) { range, lb -> range to lb }

    val model: StateFlow<InsightsModel?> = combine(store.activitiesFlow(), store.readingsFlow(), rangeAndWeight, robotFacts, clock) { acts, readings, (range, whiskerLb), (zone, filterDue), now ->
        buildInsights(acts, readings, range, zone, now, filterDue, whiskerLb)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
