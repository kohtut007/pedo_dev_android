package com.devzyden.pedodevandroid.data.step

data class StepDebugInfo(
    val registered: Boolean = false,
    val sensorName: String = "Unknown",
    val sensorVendor: String = "Unknown",
    val rawCounter: Float? = null,
    val previousCounter: Float? = null,
    val rawDelta: Int = 0,
    val acceptedDelta: Int = 0,
    val totalSteps: Int = 0,
    val vehicleBlocked: Boolean = false,
    val status: String = "Waiting for sensor",
)