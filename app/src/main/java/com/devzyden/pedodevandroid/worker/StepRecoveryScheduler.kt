package com.devzyden.pedodevandroid.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object StepRecoveryScheduler {

    private const val UNIQUE_PERIODIC_WORK =
        "pedo_step_recovery_periodic"

    private const val TAG_STEP_RECOVERY =
        "step_recovery"

    fun scheduleForTesting(
        context: Context,
    ) {
        schedule(
            context = context,
            repeatInterval = 15,
            unit = TimeUnit.MINUTES,
        )
    }

    fun scheduleForProduction(
        context: Context,
    ) {
        schedule(
            context = context,
            repeatInterval = 6,
            unit = TimeUnit.HOURS,
        )
    }

    private fun schedule(
        context: Context,
        repeatInterval: Long,
        unit: TimeUnit,
    ) {

        val request =
            PeriodicWorkRequestBuilder<StepRecoveryWorker>(
                repeatInterval,
                unit,
            )
                .addTag(TAG_STEP_RECOVERY)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS,
                )
                .build()

        WorkManager
            .getInstance(context.applicationContext)
            .enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
    }

    fun cancel(
        context: Context,
    ) {
        WorkManager
            .getInstance(context.applicationContext)
            .cancelUniqueWork(
                UNIQUE_PERIODIC_WORK,
            )
    }
}