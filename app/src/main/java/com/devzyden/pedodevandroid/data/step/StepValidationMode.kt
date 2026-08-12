package com.devzyden.pedodevandroid.data.step

enum class StepValidationMode {

    ACTIVITY_TRANSITION,

    STEP_COUNTER_FALLBACK;

    companion object {

        fun fromStoredValue(
            value: String?,
        ): StepValidationMode {

            return runCatching {
                valueOf(
                    value ?: ACTIVITY_TRANSITION.name,
                )
            }.getOrDefault(
                ACTIVITY_TRANSITION,
            )
        }
    }
}