package com.devzyden.pedodevandroid.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.devzyden.pedodevandroid.data.repository.StepRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(
    application: Application,
) : AndroidViewModel(
    application,
) {

    private val repository =
        StepRepository(
            application,
        )

    private val _uiState =
        MutableStateFlow(
            HomeUiState(),
        )

    val uiState:
            StateFlow<HomeUiState> =
        _uiState.asStateFlow()

    init {

        observeTodaySteps()
    }

    fun initializeTracking() {

        if (
            !repository.isSupported()
        ) {

            _uiState.value =
                _uiState.value.copy(
                    sensorSupported =
                        false,

                    isTracking =
                        false,

                    statusMessage =
                        "Step sensor unavailable",

                    errorMessage =
                        "This device does not provide a compatible step counter sensor.",
                )

            return
        }

        _uiState.value =
            _uiState.value.copy(
                isTracking =
                    true,

                sensorSupported =
                    true,

                statusMessage =
                    "Waiting for the first reading",

                errorMessage =
                    null,
            )
    }

    fun setTrackingStopped() {

        _uiState.value =
            _uiState.value.copy(
                isTracking =
                    false,

                statusMessage =
                    "Step tracking stopped",
            )
    }

    private fun observeTodaySteps() {

        viewModelScope.launch {

            repository
                .observeTodaySteps()
                .collect {
                        steps ->

                    _uiState.value =
                        _uiState.value.copy(
                            steps =
                                steps,

                            lastUpdatedAt =
                                System.currentTimeMillis(),

                            statusMessage =
                                when {

                                    !_uiState
                                        .value
                                        .isTracking -> {
                                        "Step tracking is not enabled"
                                    }

                                    steps == 0 -> {
                                        "Waiting for the first reading"
                                    }

                                    else -> {
                                        "Step tracking active"
                                    }
                                },
                        )
                }
        }
    }
}