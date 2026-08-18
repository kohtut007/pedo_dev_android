package com.devzyden.pedodevandroid.data.step

import kotlin.math.roundToInt

internal object StepRecoveryPolicy {

    fun evaluate(
        state: StepCounterState,
        currentCounter: Float,
        currentDate: String,
        currentElapsedRealtimeMs: Long,
        maximumDelta: Int,
    ): StepRecoveryDecision {

        val previousCounter =
            state.lastCounterValue
                ?: return StepRecoveryDecision.BaselineRequired

        val elapsedRealtimeReset =
            state.lastObservedElapsedRealtimeMs
                ?.let { previousElapsed ->

                    currentElapsedRealtimeMs <
                            previousElapsed
                }
                ?: false

        if (
            currentCounter < previousCounter ||
            elapsedRealtimeReset
        ) {
            return StepRecoveryDecision.SensorReset
        }

        val rawDelta =
            (
                    currentCounter -
                            previousCounter
                    )
                .roundToInt()
                .coerceAtLeast(0)

        if (rawDelta == 0) {
            return StepRecoveryDecision.NoDelta
        }

        if (rawDelta > maximumDelta) {
            return StepRecoveryDecision.ExcessiveDelta(
                rawDelta,
            )
        }

        if (
            state.lastObservedDate == null ||
            state.lastObservedDate != currentDate
        ) {
            return StepRecoveryDecision.CrossDayOrUnknown(
                rawDelta,
            )
        }

        return StepRecoveryDecision.SameDayDelta(
            rawDelta,
        )
    }
}

internal sealed interface StepRecoveryDecision {

    data object BaselineRequired :
        StepRecoveryDecision

    data object SensorReset :
        StepRecoveryDecision

    data object NoDelta :
        StepRecoveryDecision

    data class ExcessiveDelta(
        val rawDelta: Int,
    ) : StepRecoveryDecision

    data class CrossDayOrUnknown(
        val rawDelta: Int,
    ) : StepRecoveryDecision

    data class SameDayDelta(
        val rawDelta: Int,
    ) : StepRecoveryDecision
}
