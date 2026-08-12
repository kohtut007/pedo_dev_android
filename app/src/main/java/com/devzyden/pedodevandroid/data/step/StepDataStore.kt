package com.devzyden.pedodevandroid.data.step

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.devzyden.pedodevandroid.data.activity.ActivityMotionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.LocalDate

private val Context.stepDataStore by preferencesDataStore(
    name = "step_data",
)

class StepDataStore(
    context: Context,
) {

    private val dataStore =
        context.applicationContext.stepDataStore

    val stepState: Flow<DailyStepState> =
        dataStore.data.map { preferences ->
            mapToDailyState(
                preferences,
            )
        }

    suspend fun ensureToday() {

        val today =
            today()

        dataStore.edit { preferences ->
            resetIfDifferentDay(
                preferences = preferences,
                today = today,
            )
        }
    }

    suspend fun getSteps(): Int {

        ensureToday()

        return dataStore
            .data
            .first()[KEY_STEPS]
            ?: 0
    }

    suspend fun getLastCounterValue(): Float? {

        ensureToday()

        return dataStore
            .data
            .first()[KEY_LAST_COUNTER]
    }

    suspend fun setLastCounterValue(
        value: Float,
    ) {

        val today =
            today()

        dataStore.edit { preferences ->

            resetIfDifferentDay(
                preferences = preferences,
                today = today,
            )

            preferences[KEY_LAST_COUNTER] =
                value
        }
    }

    suspend fun setValidationMode(
        mode: StepValidationMode,
    ) {

        dataStore.edit { preferences ->

            preferences[KEY_VALIDATION_MODE] =
                mode.name
        }
    }

    suspend fun getValidationMode():
            StepValidationMode {

        val preferences =
            dataStore.data.first()

        return StepValidationMode
            .fromStoredValue(
                preferences[
                    KEY_VALIDATION_MODE
                ],
            )
    }

    suspend fun processRawStepDelta(
        rawDelta: Int,
    ): StepProcessResult {

        if (rawDelta <= 0) {

            return StepProcessResult(
                steps = getSteps(),
                acceptedDelta = 0,
                pendingSteps = 0,
                status = "Step tracking active",
            )
        }

        var result =
            StepProcessResult(
                steps = 0,
                acceptedDelta = 0,
                pendingSteps = 0,
                status = "Step tracking active",
            )

        val now =
            System.currentTimeMillis()

        val today =
            today()

        dataStore.edit { preferences ->

            resetIfDifferentDay(
                preferences = preferences,
                today = today,
            )

            expirePendingIfNeeded(
                preferences = preferences,
                now = now,
            )

            val validationMode =
                StepValidationMode.fromStoredValue(
                    preferences[
                        KEY_VALIDATION_MODE
                    ],
                )

            if (
                validationMode ==
                StepValidationMode.STEP_COUNTER_FALLBACK
            ) {

                clearPending(
                    preferences,
                )

                val currentSteps =
                    preferences[
                        KEY_STEPS
                    ] ?: 0

                val updatedSteps =
                    currentSteps + rawDelta

                preferences[
                    KEY_STEPS
                ] =
                    updatedSteps

                preferences[
                    KEY_LAST_UPDATED_AT
                ] =
                    now

                result =
                    StepProcessResult(
                        steps = updatedSteps,
                        acceptedDelta = rawDelta,
                        pendingSteps = 0,
                        status = "Step tracking active",
                    )

                return@edit
            }

            val activity =
                ActivityMotionState.fromStoredValue(
                    preferences[
                        KEY_ACTIVITY_STATE
                    ],
                )

            when {

                activity.isConfirmedOnFoot -> {

                    val recovered =
                        consumeFreshPending(
                            preferences = preferences,
                            now = now,
                        )

                    val accepted =
                        rawDelta + recovered

                    val newSteps =
                        (
                                preferences[
                                    KEY_STEPS
                                ] ?: 0
                                ) + accepted

                    preferences[
                        KEY_STEPS
                    ] =
                        newSteps

                    preferences[
                        KEY_LAST_UPDATED_AT
                    ] =
                        now

                    result =
                        StepProcessResult(
                            steps = newSteps,
                            acceptedDelta = accepted,
                            pendingSteps = 0,
                            status =
                                if (recovered > 0) {
                                    "Walking confirmed"
                                } else {
                                    "Walking detected"
                                },
                        )
                }

                activity.isRejectedTransport -> {

                    clearPending(
                        preferences,
                    )

                    result =
                        StepProcessResult(
                            steps =
                                preferences[
                                    KEY_STEPS
                                ] ?: 0,
                            acceptedDelta = 0,
                            pendingSteps = 0,
                            status =
                                if (
                                    activity ==
                                    ActivityMotionState.IN_VEHICLE
                                ) {
                                    "Vehicle movement ignored"
                                } else {
                                    "Bicycle movement ignored"
                                },
                        )
                }

                activity ==
                        ActivityMotionState.STILL -> {

                    val pending =
                        addPendingWithCap(
                            preferences = preferences,
                            delta = rawDelta,
                            maxPending = MAX_STILL_PENDING,
                            now = now,
                        )

                    result =
                        StepProcessResult(
                            steps =
                                preferences[
                                    KEY_STEPS
                                ] ?: 0,
                            acceptedDelta = 0,
                            pendingSteps = pending,
                            status =
                                if (pending > 0) {
                                    "Movement being verified"
                                } else {
                                    "Stationary movement ignored"
                                },
                        )
                }

                else -> {

                    val pending =
                        addPendingWithCap(
                            preferences = preferences,
                            delta = rawDelta,
                            maxPending = MAX_UNKNOWN_PENDING,
                            now = now,
                        )

                    result =
                        StepProcessResult(
                            steps =
                                preferences[
                                    KEY_STEPS
                                ] ?: 0,
                            acceptedDelta = 0,
                            pendingSteps = pending,
                            status = "Verifying movement…",
                        )
                }
            }
        }

        return result
    }

    suspend fun updateActivityState(
        newState: ActivityMotionState,
    ) {

        val now =
            System.currentTimeMillis()

        val today =
            today()

        dataStore.edit { preferences ->

            resetIfDifferentDay(
                preferences = preferences,
                today = today,
            )

            expirePendingIfNeeded(
                preferences = preferences,
                now = now,
            )

            preferences[
                KEY_ACTIVITY_STATE
            ] =
                newState.name

            preferences[
                KEY_ACTIVITY_UPDATED_AT
            ] =
                now

            when {

                newState.isConfirmedOnFoot -> {

                    val pending =
                        consumeFreshPending(
                            preferences = preferences,
                            now = now,
                        )

                    if (pending > 0) {

                        val currentSteps =
                            preferences[
                                KEY_STEPS
                            ] ?: 0

                        preferences[
                            KEY_STEPS
                        ] =
                            currentSteps + pending

                        preferences[
                            KEY_LAST_UPDATED_AT
                        ] =
                            now
                    }
                }

                newState.isRejectedTransport -> {

                    clearPending(
                        preferences,
                    )
                }
            }
        }
    }

    suspend fun clearActivityStateIf(
        state: ActivityMotionState,
    ) {

        dataStore.edit { preferences ->

            val current =
                ActivityMotionState
                    .fromStoredValue(
                        preferences[
                            KEY_ACTIVITY_STATE
                        ],
                    )

            if (current == state) {

                preferences[
                    KEY_ACTIVITY_STATE
                ] =
                    ActivityMotionState
                        .UNKNOWN
                        .name

                preferences[
                    KEY_ACTIVITY_UPDATED_AT
                ] =
                    System.currentTimeMillis()
            }
        }
    }

    private fun addPendingWithCap(
        preferences: MutablePreferences,
        delta: Int,
        maxPending: Int,
        now: Long,
    ): Int {

        val existing =
            preferences[
                KEY_PENDING_STEPS
            ] ?: 0

        val existingStartedAt =
            preferences[
                KEY_PENDING_STARTED_AT
            ] ?: 0L

        val stillFresh =
            existingStartedAt > 0L &&
                    now - existingStartedAt <=
                    PENDING_GRACE_MS

        val base =
            if (stillFresh) {
                existing
            } else {
                0
            }

        val updated =
            (base + delta)
                .coerceAtMost(
                    maxPending,
                )

        preferences[
            KEY_PENDING_STEPS
        ] =
            updated

        if (
            base == 0 &&
            updated > 0
        ) {

            preferences[
                KEY_PENDING_STARTED_AT
            ] =
                now
        }

        return updated
    }

    private fun consumeFreshPending(
        preferences: MutablePreferences,
        now: Long,
    ): Int {

        val pending =
            preferences[
                KEY_PENDING_STEPS
            ] ?: 0

        val startedAt =
            preferences[
                KEY_PENDING_STARTED_AT
            ] ?: 0L

        val fresh =
            pending > 0 &&
                    startedAt > 0L &&
                    now - startedAt <=
                    PENDING_GRACE_MS

        val result =
            if (fresh) {
                pending
            } else {
                0
            }

        clearPending(
            preferences,
        )

        return result
    }

    private fun expirePendingIfNeeded(
        preferences: MutablePreferences,
        now: Long,
    ) {

        val startedAt =
            preferences[
                KEY_PENDING_STARTED_AT
            ] ?: 0L

        if (
            startedAt > 0L &&
            now - startedAt >
            PENDING_GRACE_MS
        ) {

            clearPending(
                preferences,
            )
        }
    }

    private fun clearPending(
        preferences: MutablePreferences,
    ) {

        preferences[
            KEY_PENDING_STEPS
        ] =
            0

        preferences[
            KEY_PENDING_STARTED_AT
        ] =
            0L
    }

    private fun mapToDailyState(
        preferences: Preferences,
    ): DailyStepState {

        val today =
            today()

        if (
            preferences[KEY_DATE] !=
            today
        ) {

            return DailyStepState(
                date = today,
                steps = 0,
                lastCounterValue = null,
                lastUpdatedAt = 0L,
            )
        }

        return DailyStepState(
            date = today,
            steps =
                preferences[
                    KEY_STEPS
                ] ?: 0,
            lastCounterValue =
                preferences[
                    KEY_LAST_COUNTER
                ],
            lastUpdatedAt =
                preferences[
                    KEY_LAST_UPDATED_AT
                ] ?: 0L,
        )
    }

    private fun resetIfDifferentDay(
        preferences: MutablePreferences,
        today: String,
    ) {

        if (
            preferences[KEY_DATE] ==
            today
        ) {
            return
        }

        val validationMode =
            preferences[
                KEY_VALIDATION_MODE
            ] ?: StepValidationMode
                .ACTIVITY_TRANSITION
                .name

        preferences.clear()

        preferences[
            KEY_DATE
        ] =
            today

        preferences[
            KEY_STEPS
        ] =
            0

        preferences[
            KEY_ACTIVITY_STATE
        ] =
            ActivityMotionState
                .UNKNOWN
                .name

        preferences[
            KEY_VALIDATION_MODE
        ] =
            validationMode

        preferences[
            KEY_LAST_UPDATED_AT
        ] =
            System.currentTimeMillis()
    }

    private fun today(): String =
        LocalDate.now()
            .toString()

    companion object {

        private val KEY_DATE =
            stringPreferencesKey(
                "date",
            )

        private val KEY_STEPS =
            intPreferencesKey(
                "steps",
            )

        private val KEY_LAST_COUNTER =
            floatPreferencesKey(
                "last_counter",
            )

        private val KEY_LAST_UPDATED_AT =
            longPreferencesKey(
                "last_updated_at",
            )

        private val KEY_ACTIVITY_STATE =
            stringPreferencesKey(
                "activity_state",
            )

        private val KEY_ACTIVITY_UPDATED_AT =
            longPreferencesKey(
                "activity_updated_at",
            )

        private val KEY_PENDING_STEPS =
            intPreferencesKey(
                "pending_steps",
            )

        private val KEY_PENDING_STARTED_AT =
            longPreferencesKey(
                "pending_started_at",
            )

        private val KEY_VALIDATION_MODE =
            stringPreferencesKey(
                "validation_mode",
            )

        private const val PENDING_GRACE_MS =
            25_000L

        private const val MAX_STILL_PENDING =
            12

        private const val MAX_UNKNOWN_PENDING =
            16
    }
}