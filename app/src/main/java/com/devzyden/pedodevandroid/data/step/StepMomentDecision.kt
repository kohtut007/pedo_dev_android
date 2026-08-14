package com.devzyden.pedodevandroid.data.step

enum class StepMovementDecision {
    ACCEPT,
    HOLD,
    REJECT,
}

/**
 * Movement context used by StepSensorTracker.
 *
 * ACCEPT:
 *   The current sensor delta can be credited.
 *
 * HOLD:
 *   Do not credit yet. Keep a small temporary pending buffer
 *   while Activity Recognition becomes more certain.
 *
 * REJECT:
 *   Vehicle / bicycle movement is confirmed.
 */
data class StepMovementContext(
    val decision: StepMovementDecision,
    val reason: String,
    val vehicleRisk: Boolean = false,
    val lastVehicleEvidenceElapsedMs: Long = 0L,
    val debugSummary: String = "",
)