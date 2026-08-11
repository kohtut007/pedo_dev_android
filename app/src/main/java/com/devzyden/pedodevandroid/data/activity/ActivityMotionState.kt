package com.devzyden.pedodevandroid.data.activity

import com.google.android.gms.location.DetectedActivity

enum class ActivityMotionState {

    UNKNOWN,
    STILL,
    WALKING,
    RUNNING,
    ON_FOOT,
    IN_VEHICLE,
    ON_BICYCLE;

    val isConfirmedOnFoot: Boolean
        get() =
            this == WALKING ||
                    this == RUNNING ||
                    this == ON_FOOT

    val isRejectedTransport: Boolean
        get() =
            this == IN_VEHICLE ||
                    this == ON_BICYCLE

    companion object {

        fun fromDetectedActivity(
            type: Int,
        ): ActivityMotionState {

            return when (type) {

                DetectedActivity.STILL ->
                    STILL

                DetectedActivity.WALKING ->
                    WALKING

                DetectedActivity.RUNNING ->
                    RUNNING

                DetectedActivity.ON_FOOT ->
                    ON_FOOT

                DetectedActivity.IN_VEHICLE ->
                    IN_VEHICLE

                DetectedActivity.ON_BICYCLE ->
                    ON_BICYCLE

                else ->
                    UNKNOWN
            }
        }

        fun fromStoredValue(
            value: String?,
        ): ActivityMotionState {

            return runCatching {
                valueOf(value ?: UNKNOWN.name)
            }.getOrDefault(
                UNKNOWN,
            )
        }
    }
}