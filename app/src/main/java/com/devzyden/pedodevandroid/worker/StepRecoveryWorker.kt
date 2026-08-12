package com.devzyden.pedodevandroid.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.step.StepDataStore

class StepRecoveryWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(
    appContext,
    workerParams,
) {

    override suspend fun doWork(): Result {
        return try {

            val trackingPreference =
                TrackingPreference(applicationContext)

            if (!trackingPreference.trackingEnabled) {
                Log.d(
                    TAG,
                    "Tracking disabled. Recovery check skipped.",
                )

                return Result.success()
            }

            val dataStore =
                StepDataStore(applicationContext)

            /*
             * Local maintenance/reconciliation entry point.
             *
             * IMPORTANT:
             * Do NOT start StepTrackingForegroundService
             * from this background Worker.
             */
            dataStore.ensureToday()

            val steps =
                dataStore.getSteps()

            Log.d(
                TAG,
                "Periodic recovery check completed. steps=$steps",
            )

            Result.success()

        } catch (error: Exception) {

            Log.e(
                TAG,
                "Recovery check failed",
                error,
            )

            Result.retry()
        }
    }

    companion object {
        private const val TAG =
            "StepRecoveryWorker"
    }
}