package com.devzyden.pedodevandroid.data.step

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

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

    suspend fun setLastCounterValue(
        value: Float,
    ) {

        dataStore.edit { preferences ->

            preferences[
                KEY_LAST_COUNTER
            ] = value
        }
    }

    suspend fun clearCounterBaseline() {

        dataStore.edit { preferences ->

            preferences.remove(
                KEY_LAST_COUNTER,
            )
        }
    }

    companion object {

        private val KEY_LAST_COUNTER =
            floatPreferencesKey(
                "last_counter",
            )
    }
}