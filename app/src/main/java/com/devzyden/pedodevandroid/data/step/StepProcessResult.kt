package com.devzyden.pedodevandroid.data.step

data class StepProcessResult(
    val steps: Int,
    val acceptedDelta: Int,
    val pendingSteps: Int,
    val status: String,
)