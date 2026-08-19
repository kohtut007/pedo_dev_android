package com.devzyden.pedodevandroid.data.repository

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import com.devzyden.pedodevandroid.data.local.PedoDatabase
import com.devzyden.pedodevandroid.data.local.entity.DailyStepEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.YearMonth

class StepRepository(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    private val database =
        PedoDatabase.getInstance(
            appContext,
        )

    private val dailyStepDao =
        database.dailyStepDao()

    private val sensorManager =
        appContext.getSystemService(
            Context.SENSOR_SERVICE,
        ) as SensorManager

    fun isSupported(): Boolean {

        return sensorManager
            .getDefaultSensor(
                Sensor.TYPE_STEP_COUNTER,
            ) != null
    }

    fun observeTodaySteps():
            Flow<Int> {

        return dailyStepDao
            .observeDay(
                today(),
            )
            .map {

                /*
                 * This Flow can live across midnight inside the
                 * ForegroundService. Always resolve the actual
                 * current date when Room invalidates the query.
                 */
                dailyStepDao
                    .getStepCount(
                        today(),
                    )
                    .coerceAtLeast(0)
            }
    }

    suspend fun getTodaySteps():
            Int {

        return dailyStepDao
            .getStepCount(
                today(),
            )
    }

    suspend fun addSteps(
        delta: Int,
    ): Int {

        return dailyStepDao.addSteps(
            date = today(),
            delta = delta,
            updatedAt =
                System.currentTimeMillis(),
        )
    }

    fun observeMonth(
        yearMonth: YearMonth,
    ): Flow<List<DailyStepEntity>> {

        return dailyStepDao
            .observeRange(
                startDate =
                    yearMonth
                        .atDay(1)
                        .toString(),

                endDate =
                    yearMonth
                        .atEndOfMonth()
                        .toString(),
            )
    }

    fun observeMonthTotal(
        yearMonth: YearMonth,
    ): Flow<Int> {

        return dailyStepDao
            .observeTotalForRange(
                startDate =
                    yearMonth
                        .atDay(1)
                        .toString(),

                endDate =
                    yearMonth
                        .atEndOfMonth()
                        .toString(),
            )
    }

    private fun today():
            String {

        return LocalDate
            .now()
            .toString()
    }
}