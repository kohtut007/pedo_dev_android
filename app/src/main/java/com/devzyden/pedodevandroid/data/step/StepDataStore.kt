package com.devzyden.pedodevandroid.data.step

import android.content.Context
import androidx.datastore.preferences.core.Preferences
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
            mapState(preferences)
        }

    suspend fun ensureToday() {

        val today =
            today()

        dataStore.edit { preferences ->

            if (
                preferences[KEY_DATE] ==
                today
            ) {
                return@edit
            }

            /*
             * Preserve the raw hardware counter baseline.
             *
             * TYPE_STEP_COUNTER is cumulative since boot,
             * so daily app steps reset but raw baseline
             * should not blindly disappear.
             */
            val previousCounter =
                preferences[KEY_LAST_COUNTER]

            preferences.clear()

            preferences[KEY_DATE] =
                today

            preferences[KEY_STEPS] =
                0

            previousCounter?.let {
                preferences[KEY_LAST_COUNTER] =
                    it
            }

            preferences[KEY_LAST_UPDATED_AT] =
                System.currentTimeMillis()
        }
    }

    suspend fun getSteps(): Int {

        ensureToday()

        return dataStore
            .data
            .first()[KEY_STEPS]
            ?: 0
    }

    suspend fun addSteps(
        delta: Int,
    ): Int {

        if (delta <= 0) {
            return getSteps()
        }

        ensureToday()

        var updatedSteps =
            0

        dataStore.edit { preferences ->

            val current =
                preferences[KEY_STEPS]
                    ?: 0

            updatedSteps =
                (current + delta)
                    .coerceAtLeast(0)

            preferences[KEY_STEPS] =
                updatedSteps

            preferences[KEY_LAST_UPDATED_AT] =
                System.currentTimeMillis()
        }

        return updatedSteps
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

        ensureToday()

        dataStore.edit { preferences ->

            preferences[KEY_LAST_COUNTER] =
                value
        }
    }

    suspend fun clearCounterBaseline() {

        dataStore.edit { preferences ->

            preferences.remove(
                KEY_LAST_COUNTER,
            )
        }
    }

    private fun mapState(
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
                lastCounterValue =
                    preferences[KEY_LAST_COUNTER],
                lastUpdatedAt = 0L,
            )
        }

        return DailyStepState(
            date =
                today,
            steps =
                preferences[KEY_STEPS]
                    ?: 0,
            lastCounterValue =
                preferences[KEY_LAST_COUNTER],
            lastUpdatedAt =
                preferences[KEY_LAST_UPDATED_AT]
                    ?: 0L,
        )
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
    }
}