package com.devzyden.pedodevandroid.data.activity

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * Vehicle-only negative filter.
 *
 * TYPE_STEP_COUNTER remains the actual step source.
 * This class never generates steps.
 *
 * Its only purpose is to answer:
 * "Should the current candidate step delta be blocked because
 * the phone is confidently in a vehicle / on a bicycle?"
 */
class VehicleActivityMonitor(
    context: Context,
) {

    private val appContext = context.applicationContext

    private var pendingIntent: PendingIntent? = null
    private var receiver: BroadcastReceiver? = null

    private var candidateVehicle = false
    private var candidateHits = 0

    @Volatile
    private var started = false

    fun start(): Boolean {

        if (started) {
            return true
        }

        if (!hasActivityRecognitionPermission()) {
            Log.w(TAG, "Activity Recognition permission not granted")
            VehicleMotionState.setFilterAvailable(false)
            return false
        }

        val playServicesResult =
            GoogleApiAvailability
                .getInstance()
                .isGooglePlayServicesAvailable(appContext)

        if (playServicesResult != ConnectionResult.SUCCESS) {
            Log.w(
                TAG,
                "Google Play Services unavailable: $playServicesResult"
            )

            VehicleMotionState.setFilterAvailable(false)
            return false
        }

        registerReceiver()

        val pi = createPendingIntent()
        pendingIntent = pi

        ActivityRecognition
            .getClient(appContext)
            .requestActivityUpdates(
                UPDATE_INTERVAL_MS,
                pi
            )
            .addOnSuccessListener {
                started = true
                VehicleMotionState.setFilterAvailable(true)

                Log.d(TAG, "Activity Recognition started")
            }
            .addOnFailureListener { error ->
                Log.w(
                    TAG,
                    "Unable to start Activity Recognition",
                    error
                )

                VehicleMotionState.setFilterAvailable(false)
                cleanupReceiver()
            }

        return true
    }

    fun stop() {

        val pi = pendingIntent

        if (pi != null) {
            runCatching {
                ActivityRecognition
                    .getClient(appContext)
                    .removeActivityUpdates(pi)
            }.onFailure {
                Log.w(TAG, "removeActivityUpdates failed", it)
            }

            pi.cancel()
        }

        pendingIntent = null

        cleanupReceiver()

        candidateHits = 0
        candidateVehicle = false
        started = false

        VehicleMotionState.reset()

        Log.d(TAG, "Activity Recognition stopped")
    }

    private fun registerReceiver() {

        if (receiver != null) return

        val newReceiver =
            object : BroadcastReceiver() {

                override fun onReceive(
                    context: Context?,
                    intent: Intent?,
                ) {
                    if (intent == null) return

                    if (!ActivityRecognitionResult.hasResult(intent)) {
                        return
                    }

                    val result =
                        ActivityRecognitionResult.extractResult(intent)
                            ?: return

                    handleActivityResult(result)
                }
            }

        val filter =
            IntentFilter(ACTION_ACTIVITY_UPDATE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(
                newReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(
                newReceiver,
                filter,
            )
        }

        receiver = newReceiver
    }

    private fun createPendingIntent(): PendingIntent {

        val intent =
            Intent(ACTION_ACTIVITY_UPDATE)
                .setPackage(appContext.packageName)

        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_MUTABLE,
        )
    }

    private fun handleActivityResult(
        result: ActivityRecognitionResult,
    ) {

        val activity =
            result.mostProbableActivity

        val confidence =
            activity.confidence

        val now =
            SystemClock.elapsedRealtime()

        VehicleMotionState.recordActivity(
            activityType = activity.type,
            confidence = confidence,
            timestampElapsedMs = now,
        )

        if (confidence < MIN_CONFIDENCE) {
            Log.d(
                TAG,
                "Low confidence ignored: " +
                        "type=${activity.type} confidence=$confidence"
            )
            return
        }

        val detectedVehicle =
            when (activity.type) {

                DetectedActivity.IN_VEHICLE,
                DetectedActivity.ON_BICYCLE -> true

                else -> false
            }

        if (detectedVehicle != candidateVehicle) {
            candidateVehicle = detectedVehicle
            candidateHits = 1
        } else {
            candidateHits++
        }

        val requiredHits =
            when {
                /*
                 * A very confident vehicle classification can
                 * block immediately.
                 */
                detectedVehicle &&
                        confidence >= HIGH_VEHICLE_CONFIDENCE -> 1

                /*
                 * Otherwise require consecutive classifications
                 * to reduce random false vehicle detection.
                 */
                detectedVehicle -> VEHICLE_REQUIRED_HITS

                /*
                 * Releasing the vehicle block is deliberately
                 * conservative too.
                 */
                else -> EXIT_REQUIRED_HITS
            }

        if (candidateHits < requiredHits) {
            return
        }

        VehicleMotionState.updateVehicleState(
            isVehicle = detectedVehicle,
            activityType = activity.type,
            confidence = confidence,
            timestampElapsedMs = now,
        )

        Log.d(
            TAG,
            "Vehicle state=$detectedVehicle " +
                    "type=${activity.type} " +
                    "confidence=$confidence"
        )
    }

    private fun cleanupReceiver() {

        receiver?.let {
            runCatching {
                appContext.unregisterReceiver(it)
            }
        }

        receiver = null
    }

    private fun hasActivityRecognitionPermission(): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true
        }

        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACTIVITY_RECOGNITION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {

        private const val TAG =
            "VehicleActivityMonitor"

        private const val ACTION_ACTIVITY_UPDATE =
            "com.devzyden.pedodevandroid.ACTIVITY_UPDATE"

        private const val REQUEST_CODE = 7301

        /*
         * Stepsy currently uses 15 seconds.
         *
         * For this controlled validation build use 10 seconds
         * for somewhat faster vehicle detection without asking
         * for the fastest possible rate.
         */
        private const val UPDATE_INTERVAL_MS = 10_000L

        private const val MIN_CONFIDENCE = 60

        private const val HIGH_VEHICLE_CONFIDENCE = 80

        private const val VEHICLE_REQUIRED_HITS = 2

        private const val EXIT_REQUIRED_HITS = 2
    }
}


/**
 * Process-local snapshot used by the repository when validating
 * TYPE_STEP_COUNTER deltas.
 *
 * IMPORTANT:
 * A stale activity classification must never remain VEHICLE forever.
 */
object VehicleMotionState {

    data class Snapshot(
        val filterAvailable: Boolean = false,
        val isVehicle: Boolean = false,
        val activityType: Int = DetectedActivity.UNKNOWN,
        val confidence: Int = 0,
        val lastActivityElapsedMs: Long = 0L,
    ) {

        val activityAgeMs: Long
            get() {
                if (lastActivityElapsedMs <= 0L) {
                    return Long.MAX_VALUE
                }

                return (
                        SystemClock.elapsedRealtime() -
                                lastActivityElapsedMs
                        ).coerceAtLeast(0L)
            }

        val isFresh: Boolean
            get() =
                activityAgeMs <= ACTIVITY_STALE_AFTER_MS

        val shouldBlockSteps: Boolean
            get() =
                filterAvailable &&
                        isFresh &&
                        isVehicle
    }

    @Volatile
    private var state =
        Snapshot()

    fun snapshot(): Snapshot =
        state

    internal fun setFilterAvailable(
        available: Boolean,
    ) {
        state =
            state.copy(
                filterAvailable = available,
            )
    }

    internal fun recordActivity(
        activityType: Int,
        confidence: Int,
        timestampElapsedMs: Long,
    ) {
        state =
            state.copy(
                activityType = activityType,
                confidence = confidence,
                lastActivityElapsedMs = timestampElapsedMs,
            )
    }

    internal fun updateVehicleState(
        isVehicle: Boolean,
        activityType: Int,
        confidence: Int,
        timestampElapsedMs: Long,
    ) {
        state =
            Snapshot(
                filterAvailable = true,
                isVehicle = isVehicle,
                activityType = activityType,
                confidence = confidence,
                lastActivityElapsedMs = timestampElapsedMs,
            )
    }

    internal fun reset() {
        state =
            Snapshot()
    }

    private const val ACTIVITY_STALE_AFTER_MS =
        35_000L
}