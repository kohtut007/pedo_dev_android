package com.devzyden.pedodevandroid.data.step

data class DailyStepState(
    val date: String,
    val steps: Int,
    val lastCounterValue: Float?,
    val lastUpdatedAt: Long,
)