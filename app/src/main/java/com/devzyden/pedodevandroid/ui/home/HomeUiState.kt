package com.devzyden.pedodevandroid.ui.home

data class HomeUiState(

    val steps: Int = 0,

    val recoveredUnvalidatedSteps: Int = 0,

    val dailyGoal: Int = 8_000,

    val isTracking: Boolean = false,

    val sensorSupported: Boolean = true,

    val statusMessage: String =
        "Step tracking is not enabled",

    val lastUpdatedAt: Long = 0L,

    val errorMessage: String? = null,
) {

    val displayedSteps: Int
        get() =
            (steps.toLong() +
                    recoveredUnvalidatedSteps)
                .coerceAtMost(
                    Int.MAX_VALUE.toLong(),
                )
                .toInt()

    val remainingSteps: Int
        get() =
            (dailyGoal - steps)
                .coerceAtLeast(0)

    val progressPercent: Int
        get() {

            if (dailyGoal <= 0) {
                return 0
            }

            return (
                    steps * 100f /
                            dailyGoal
                    )
                .toInt()
                .coerceIn(
                    0,
                    100,
                )
        }
}
