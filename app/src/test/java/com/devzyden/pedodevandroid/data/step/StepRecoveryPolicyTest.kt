package com.devzyden.pedodevandroid.data.step

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class StepRecoveryPolicyTest {

    @Test
    fun sameDaySameBoot_returnsRecoverableDelta() {

        val decision =
            evaluate(
                previousRaw = 12_500f,
                currentRaw = 13_200f,
            )

        assertEquals(
            StepRecoveryDecision.SameDayDelta(700),
            decision,
        )
    }

    @Test
    fun calendarBoundary_isNotAttributedToToday() {

        val decision =
            evaluate(
                previousRaw = 12_500f,
                currentRaw = 12_700f,
                previousDate = "2026-08-17",
            )

        assertEquals(
            StepRecoveryDecision.CrossDayOrUnknown(200),
            decision,
        )
    }

    @Test
    fun missingLegacyDate_isNotAttributedToToday() {

        val decision =
            evaluate(
                previousRaw = 12_500f,
                currentRaw = 12_600f,
                previousDate = null,
            )

        assertEquals(
            StepRecoveryDecision.CrossDayOrUnknown(100),
            decision,
        )
    }

    @Test
    fun negativeCounterDelta_isSensorReset() {

        val decision =
            evaluate(
                previousRaw = 12_500f,
                currentRaw = 100f,
            )

        assertSame(
            StepRecoveryDecision.SensorReset,
            decision,
        )
    }

    @Test
    fun elapsedRealtimeRollback_detectsRebootEvenWhenRawIsHigher() {

        val decision =
            evaluate(
                previousRaw = 100f,
                currentRaw = 150f,
                previousElapsedMs = 900_000L,
                currentElapsedMs = 10_000L,
            )

        assertSame(
            StepRecoveryDecision.SensorReset,
            decision,
        )
    }

    @Test
    fun excessiveDelta_isRejected() {

        val decision =
            evaluate(
                previousRaw = 10_000f,
                currentRaw = 15_001f,
            )

        assertEquals(
            StepRecoveryDecision.ExcessiveDelta(5_001),
            decision,
        )
    }

    @Test
    fun repeatedReading_hasNoDelta() {

        val decision =
            evaluate(
                previousRaw = 12_500f,
                currentRaw = 12_500f,
            )

        assertSame(
            StepRecoveryDecision.NoDelta,
            decision,
        )
    }

    private fun evaluate(
        previousRaw: Float,
        currentRaw: Float,
        previousDate: String? = TODAY,
        previousElapsedMs: Long = 100_000L,
        currentElapsedMs: Long = 200_000L,
    ): StepRecoveryDecision {

        return StepRecoveryPolicy.evaluate(
            state =
                StepCounterState(
                    lastCounterValue = previousRaw,
                    lastObservedDate = previousDate,
                    lastObservedAtEpochMs = 1_000L,
                    lastObservedElapsedRealtimeMs =
                        previousElapsedMs,
                ),
            currentCounter = currentRaw,
            currentDate = TODAY,
            currentElapsedRealtimeMs = currentElapsedMs,
            maximumDelta = 5_000,
        )
    }

    companion object {

        private const val TODAY =
            "2026-08-18"
    }
}
