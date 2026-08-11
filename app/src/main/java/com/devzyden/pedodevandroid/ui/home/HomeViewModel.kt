package com.devzyden.pedodevandroid.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.devzyden.pedodevandroid.data.repository.StepRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class HomeViewModel(
    application: Application,
) : AndroidViewModel(application) {

    private val repository =
        StepRepository(
            application,
        )

    private val _uiState =
        MutableStateFlow(
            HomeUiState(),
        )

    val uiState: StateFlow<HomeUiState> =
        _uiState.asStateFlow()

    init {

        observeSteps()
    }

    fun initializeTracking() {

        if (!repository.isSupported()) {

            _uiState.value =
                _uiState.value.copy(
                    isTracking = false,
                    isLoading = false,
                    statusMessage =
                        "Step sensor unavailable",
                    errorMessage =
                        "This device does not provide a compatible step sensor.",
                )

            return
        }

        _uiState.value =
            _uiState.value.copy(
                isTracking = true,
                isLoading = false,
                statusMessage =
                    "Step tracking active",
            )

        viewModelScope.launch {
            repository.ensureToday()
        }
    }

    /*
     * Kept for MainActivity compatibility.
     * DataStore Flow already updates automatically.
     */
    fun refreshSteps() {

        viewModelScope.launch {
            repository.ensureToday()
        }
    }

    /*
     * No polling is required anymore.
     */
    fun startVisibleRefresh() = Unit

    fun stopVisibleRefresh() = Unit

    private fun observeSteps() {

        viewModelScope.launch {

            repository.stepState.collect { state ->

                _uiState.value =
                    _uiState.value.copy(
                        steps =
                            state.steps,
                        lastUpdated =
                            formatLastUpdated(
                                state.lastUpdatedAt,
                            ),
                    )
            }
        }
    }

    private fun formatLastUpdated(
        timestamp: Long,
    ): String? {

        if (timestamp <= 0L) {
            return null
        }

        return Instant
            .ofEpochMilli(
                timestamp,
            )
            .atZone(
                ZoneId.systemDefault(),
            )
            .format(
                DateTimeFormatter.ofPattern(
                    "h:mm a",
                ),
            )
    }
}