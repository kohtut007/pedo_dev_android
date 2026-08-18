package com.devzyden.pedodevandroid.data.step

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.LocalDate

private val Context.stepCounterDataStore
        by preferencesDataStore(
            name = "step_counter_state",
        )

class StepCounterStateStore(
    context: Context,
) {

    private val dataStore =
        context.applicationContext
            .stepCounterDataStore

    suspend fun getLastCounterValue():
            Float? {

        return dataStore
            .data
            .first()[KEY_LAST_COUNTER]
    }

    suspend fun getState():
            StepCounterState {

        val preferences =
            dataStore
                .data
                .first()

        return StepCounterState(
            lastCounterValue =
                preferences[KEY_LAST_COUNTER],

            lastObservedDate =
                preferences[KEY_LAST_OBSERVED_DATE],

            lastObservedAtEpochMs =
                preferences[KEY_LAST_OBSERVED_AT_EPOCH_MS],

            lastObservedElapsedRealtimeMs =
                preferences[KEY_LAST_OBSERVED_ELAPSED_MS],
        )
    }

    suspend fun setLastCounterValue(
        value: Float,
    ) {

        recordObservation(
            value = value,
            date = LocalDate.now().toString(),
            observedAtEpochMs = System.currentTimeMillis(),
            observedElapsedRealtimeMs =
                android.os.SystemClock.elapsedRealtime(),
        )
    }

    suspend fun recordObservation(
        value: Float,
        date: String,
        observedAtEpochMs: Long,
        observedElapsedRealtimeMs: Long,
    ) {

        dataStore.edit { preferences ->

            preferences[
                KEY_LAST_COUNTER
            ] = value

            preferences[
                KEY_LAST_OBSERVED_DATE
            ] = date

            preferences[
                KEY_LAST_OBSERVED_AT_EPOCH_MS
            ] = observedAtEpochMs

            preferences[
                KEY_LAST_OBSERVED_ELAPSED_MS
            ] = observedElapsedRealtimeMs
        }
    }

    suspend fun recordRecoveredDelta(
        value: Float,
        date: String,
        observedAtEpochMs: Long,
        observedElapsedRealtimeMs: Long,
        recoveredDelta: Int,
    ) {

        dataStore.edit { preferences ->

            preferences[
                KEY_LAST_COUNTER
            ] = value

            preferences[
                KEY_LAST_OBSERVED_DATE
            ] = date

            preferences[
                KEY_LAST_OBSERVED_AT_EPOCH_MS
            ] = observedAtEpochMs

            preferences[
                KEY_LAST_OBSERVED_ELAPSED_MS
            ] = observedElapsedRealtimeMs

            val existing =
                if (
                    preferences[KEY_RECOVERED_DATE] ==
                    date
                ) {
                    preferences[KEY_RECOVERED_UNVALIDATED_STEPS]
                        ?: 0
                } else {
                    0
                }

            val updated =
                (
                        existing.toLong() +
                                recoveredDelta.coerceAtLeast(0)
                        )
                    .coerceAtMost(
                        MAX_STORED_RECOVERED_STEPS.toLong(),
                    )
                    .toInt()

            preferences[
                KEY_RECOVERED_DATE
            ] = date

            preferences[
                KEY_RECOVERED_UNVALIDATED_STEPS
            ] = updated
        }
    }

    fun observeRecoveredUnvalidatedSteps(
        date: String,
    ): Flow<Int> {

        return dataStore
            .data
            .map { preferences ->

                if (
                    preferences[KEY_RECOVERED_DATE] ==
                    date
                ) {
                    preferences[KEY_RECOVERED_UNVALIDATED_STEPS]
                        ?: 0
                } else {
                    0
                }
            }
    }

    suspend fun clearCounterBaseline() {

        dataStore.edit { preferences ->

            preferences.remove(
                KEY_LAST_COUNTER,
            )

            preferences.remove(
                KEY_LAST_OBSERVED_DATE,
            )

            preferences.remove(
                KEY_LAST_OBSERVED_AT_EPOCH_MS,
            )

            preferences.remove(
                KEY_LAST_OBSERVED_ELAPSED_MS,
            )
        }
    }

    companion object {

        private val KEY_LAST_COUNTER =
            floatPreferencesKey(
                "last_counter",
            )

        private val KEY_LAST_OBSERVED_DATE =
            stringPreferencesKey(
                "last_observed_date",
            )

        private val KEY_LAST_OBSERVED_AT_EPOCH_MS =
            longPreferencesKey(
                "last_observed_at_epoch_ms",
            )

        private val KEY_LAST_OBSERVED_ELAPSED_MS =
            longPreferencesKey(
                "last_observed_elapsed_ms",
            )

        private val KEY_RECOVERED_DATE =
            stringPreferencesKey(
                "recovered_unvalidated_date",
            )

        private val KEY_RECOVERED_UNVALIDATED_STEPS =
            intPreferencesKey(
                "recovered_unvalidated_steps",
            )

        private const val MAX_STORED_RECOVERED_STEPS =
            20_000
    }
}

data class StepCounterState(
    val lastCounterValue: Float? = null,
    val lastObservedDate: String? = null,
    val lastObservedAtEpochMs: Long? = null,
    val lastObservedElapsedRealtimeMs: Long? = null,
)
