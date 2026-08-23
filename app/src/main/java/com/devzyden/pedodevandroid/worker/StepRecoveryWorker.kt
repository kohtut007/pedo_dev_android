package com.devzyden.pedodevandroid.worker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.service.StepTrackingForegroundService

class StepRecoveryWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : Worker(
    appContext,
    workerParams,
) {

    override fun doWork(): Result {

        Log.d(
            TAG,
            "Recovery worker started. attempt=$runAttemptCount",
        )

        val preference =
            TrackingPreference(
                applicationContext,
            )

        /*
         * Never restart tracking after an intentional user stop.
         */
        if (
            !preference.trackingEnabled
        ) {

            Log.d(
                TAG,
                "Recovery skipped: tracking disabled by user.",
            )

            return Result.success()
        }

        if (
            !hasActivityRecognitionPermission()
        ) {

            Log.w(
                TAG,
                "Recovery skipped: ACTIVITY_RECOGNITION permission missing.",
            )

            return Result.success()
        }

        return try {

            val serviceIntent =
                Intent(
                    applicationContext,
                    StepTrackingForegroundService::class.java,
                )

            ContextCompat
                .startForegroundService(
                    applicationContext,
                    serviceIntent,
                )

            Log.i(
                TAG,
                "StepTrackingForegroundService recovery requested.",
            )

            Result.success()

        } catch (exception: SecurityException) {

            Log.e(
                TAG,
                "Recovery blocked by security restriction.",
                exception,
            )

            Result.success()

        } catch (exception: IllegalStateException) {

            Log.w(
                TAG,
                "Foreground service start currently not allowed. attempt=$runAttemptCount",
                exception,
            )

            if (
                runAttemptCount <
                MAX_RETRY_ATTEMPTS
            ) {
                Result.retry()
            } else {
                Result.failure()
            }

        } catch (exception: Exception) {

            Log.e(
                TAG,
                "Unexpected recovery failure. attempt=$runAttemptCount",
                exception,
            )

            if (
                runAttemptCount <
                MAX_RETRY_ATTEMPTS
            ) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    private fun hasActivityRecognitionPermission():
            Boolean {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.Q
        ) {
            return true
        }

        return ContextCompat
            .checkSelfPermission(
                applicationContext,
                Manifest.permission.ACTIVITY_RECOGNITION,
            ) ==
                PackageManager.PERMISSION_GRANTED
    }

    companion object {

        private const val TAG =
            "StepRecoveryWorker"

        private const val MAX_RETRY_ATTEMPTS =
            3
    }
}