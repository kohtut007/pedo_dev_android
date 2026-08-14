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
import com.devzyden.pedodevandroid.data.service.StepTrackingForegroundService

/**
 * Recovery worker for the pedometer foreground service.
 *
 * Responsibilities:
 * - Runs only as a lightweight recovery trigger.
 * - Does NOT read sensors or count steps itself.
 * - Does NOT duplicate Room/repository step logic.
 * - Restarts StepTrackingForegroundService when Android allows it.
 *
 * StepTrackingForegroundService remains the owner of TYPE_STEP_COUNTER.
 * Persisted Room state is restored by the service/repository after restart.
 */

class StepRecoveryWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        Log.d(TAG, "Recovery worker started. attempt=$runAttemptCount")

        if (!hasActivityRecognitionPermission()) {
            Log.w(
                TAG,
                "Recovery skipped: ACTIVITY_RECOGNITION permission is not granted."
            )
            return Result.success()
        }

        return try {
            val serviceIntent = Intent(
                applicationContext,
                StepTrackingForegroundService::class.java
            )

            ContextCompat.startForegroundService(
                applicationContext,
                serviceIntent
            )

            Log.i(TAG, "StepTrackingForegroundService recovery requested.")
            Result.success()

        } catch (exception: SecurityException) {
            Log.e(
                TAG,
                "Recovery blocked by permission/security restriction.",
                exception
            )

            Result.success()

        } catch (exception: IllegalStateException) {
            /*
             * Android 12+ can reject foreground-service starts while the app
             * is in the background. WorkManager must not enter an aggressive
             * retry loop in that situation.
             *
             * The next scheduled recovery, app launch, or allowed service
             * start can recover tracking.
             */
            Log.w(
                TAG,
                "Foreground service start is currently not allowed.",
                exception
            )

            Result.success()

        } catch (exception: Exception) {
            Log.e(
                TAG,
                "Unexpected recovery failure. attempt=$runAttemptCount",
                exception
            )

            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    private fun hasActivityRecognitionPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true
        }

        return ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TAG = "StepRecoveryWorker"
        private const val MAX_RETRY_ATTEMPTS = 3
    }
}