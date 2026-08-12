package com.devzyden.pedodevandroid.data.repository

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import com.devzyden.pedodevandroid.data.step.DailyStepState
import com.devzyden.pedodevandroid.data.step.StepDataStore
import kotlinx.coroutines.flow.Flow

class StepRepository(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    private val stepDataStore =
        StepDataStore(
            appContext,
        )

    private val sensorManager =
        appContext.getSystemService(
            Context.SENSOR_SERVICE,
        ) as SensorManager

    val stepState: Flow<DailyStepState> =
        stepDataStore.stepState

    fun isSupported(): Boolean {

        return sensorManager
            .getDefaultSensor(
                Sensor.TYPE_STEP_COUNTER,
            ) != null
    }

    suspend fun ensureToday() {

        stepDataStore.ensureToday()
    }

    suspend fun getTodaySteps(): Int {

        return stepDataStore.getSteps()
    }
}