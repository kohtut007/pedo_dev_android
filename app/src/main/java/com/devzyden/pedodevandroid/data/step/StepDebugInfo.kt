package com.devzyden.pedodevandroid.data.step

data class StepDebugInfo(
    val registered: Boolean = false,
    val sensorName: String = "Unknown",
    val rawCounter: Float? = null,
    val previousCounter: Float? = null,
    val rawDelta: Int = 0,
    val validationMode: String = "Unknown",
    val acceptedDelta: Int = 0,
    val totalSteps: Int = 0,
    val status: String = "No sensor event yet",
)