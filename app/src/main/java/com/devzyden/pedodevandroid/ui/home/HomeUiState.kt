package com.devzyden.pedodevandroid.ui.home

data class HomeUiState(

    val steps: Int = 0,

    val isTracking: Boolean = false,

    val isLoading: Boolean = false,

    val isRefreshing: Boolean = false,

    val statusMessage: String =
        "Step tracking is not enabled",

    val lastUpdated: String? = null,

    val errorMessage: String? = null,
)