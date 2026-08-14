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

class ActivityRecognitionGate(
    context: Context
) {

    enum class MotionState {
        PEDESTRIAN,
        VEHICLE,
        STILL,
        UNKNOWN
    }

    data class Snapshot(
        val state: MotionState = MotionState.UNKNOWN,
        val activityType: Int = DetectedActivity.UNKNOWN,
        val confidence: Int = 0,
        val updatedAtElapsedMs: Long = 0L
    )

    private val appContext = context.applicationContext

    private var pendingIntent: PendingIntent? = null
    private var receiver: BroadcastReceiver? = null

    @Volatile
    private var currentSnapshot = Snapshot()

    private var candidateState = MotionState.UNKNOWN
    private var candidateSinceElapsedMs = 0L

    fun start(): Boolean {
        if (!hasPermission()) {
            Log.w(TAG, "ACTIVITY_RECOGNITION permission not granted")
            return false
        }

        val playServicesAvailable =
            GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(appContext) ==
                    ConnectionResult.SUCCESS

        if (!playServicesAvailable) {
            Log.w(TAG, "Google Play Services unavailable")
            return false
        }

        if (receiver != null) {
            return true
        }

        registerReceiver()
        requestUpdates()

        return true
    }

    fun stop() {
        pendingIntent?.let { intent ->
            runCatching {
                ActivityRecognition.getClient(appContext)
                    .removeActivityUpdates(intent)
            }.onFailure {
                Log.w(TAG, "removeActivityUpdates failed", it)
            }

            intent.cancel()
        }

        pendingIntent = null

        receiver?.let {
            runCatching {
                appContext.unregisterReceiver(it)
            }
        }

        receiver = null

        currentSnapshot = Snapshot()
        candidateState = MotionState.UNKNOWN
        candidateSinceElapsedMs = 0L
    }

    /**
     * Returns UNKNOWN when the last Activity Recognition result is stale.
     *
     * Never keep an old WALKING state forever and continue accepting steps.
     */
    fun snapshot(): Snapshot {
        val snapshot = currentSnapshot

        if (snapshot.updatedAtElapsedMs == 0L) {
            return Snapshot()
        }

        val age =
            SystemClock.elapsedRealtime() -
                    snapshot.updatedAtElapsedMs

        return if (age > ACTIVITY_STALE_AFTER_MS) {
            Snapshot(
                state = MotionState.UNKNOWN,
                activityType = snapshot.activityType,
                confidence = snapshot.confidence,
                updatedAtElapsedMs = snapshot.updatedAtElapsedMs
            )
        } else {
            snapshot
        }
    }

    private fun registerReceiver() {
        val activityReceiver =
            object : BroadcastReceiver() {

                override fun onReceive(
                    context: Context?,
                    intent: Intent?
                ) {
                    if (intent == null) return

                    if (!ActivityRecognitionResult.hasResult(intent)) {
                        return
                    }

                    val result =
                        ActivityRecognitionResult.extractResult(intent)
                            ?: return

                    process(result)
                }
            }

        val filter = IntentFilter(ACTION_ACTIVITY_UPDATE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(
                activityReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(
                activityReceiver,
                filter
            )
        }

        receiver = activityReceiver
    }

    private fun requestUpdates() {
        val intent =
            Intent(ACTION_ACTIVITY_UPDATE)
                .setPackage(appContext.packageName)

        val activityPendingIntent =
            PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_MUTABLE
            )

        pendingIntent = activityPendingIntent

        ActivityRecognition
            .getClient(appContext)
            .requestActivityUpdates(
                UPDATE_INTERVAL_MS,
                activityPendingIntent
            )
            .addOnFailureListener {
                Log.w(
                    TAG,
                    "requestActivityUpdates failed",
                    it
                )
            }
    }

    private fun process(
        result: ActivityRecognitionResult
    ) {
        val activity =
            result.mostProbableActivity

        val confidence =
            activity.confidence

        val now =
            SystemClock.elapsedRealtime()

        if (confidence < MIN_CONFIDENCE) {
            updateCandidate(
                MotionState.UNKNOWN,
                activity.type,
                confidence,
                now
            )
            return
        }

        val newState =
            when (activity.type) {

                DetectedActivity.WALKING,
                DetectedActivity.ON_FOOT,
                DetectedActivity.RUNNING ->
                    MotionState.PEDESTRIAN

                DetectedActivity.IN_VEHICLE,
                DetectedActivity.ON_BICYCLE ->
                    MotionState.VEHICLE

                DetectedActivity.STILL ->
                    MotionState.STILL

                else ->
                    MotionState.UNKNOWN
            }

        updateCandidate(
            state = newState,
            activityType = activity.type,
            confidence = confidence,
            now = now
        )
    }

    private fun updateCandidate(
        state: MotionState,
        activityType: Int,
        confidence: Int,
        now: Long
    ) {
        if (state != candidateState) {
            candidateState = state
            candidateSinceElapsedMs = now

            Log.d(
                TAG,
                "Candidate: $state confidence=$confidence"
            )

            return
        }

        val requiredStability =
            when (state) {
                MotionState.VEHICLE ->
                    VEHICLE_STABILITY_MS

                MotionState.PEDESTRIAN ->
                    PEDESTRIAN_STABILITY_MS

                MotionState.STILL ->
                    STILL_STABILITY_MS

                MotionState.UNKNOWN ->
                    UNKNOWN_STABILITY_MS
            }

        if (
            currentSnapshot.state != state &&
            now - candidateSinceElapsedMs >= requiredStability
        ) {
            currentSnapshot =
                Snapshot(
                    state = state,
                    activityType = activityType,
                    confidence = confidence,
                    updatedAtElapsedMs = now
                )

            Log.d(
                TAG,
                "Committed: $state confidence=$confidence"
            )
        } else if (currentSnapshot.state == state) {

            // Refresh timestamp/confidence of the committed state.
            currentSnapshot =
                currentSnapshot.copy(
                    activityType = activityType,
                    confidence = confidence,
                    updatedAtElapsedMs = now
                )
        }
    }

    private fun hasPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACTIVITY_RECOGNITION
                ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {

        private const val TAG =
            "ActivityRecognitionGate"

        private const val ACTION_ACTIVITY_UPDATE =
            "com.devzyden.pedodevandroid.ACTIVITY_UPDATE"

        private const val REQUEST_CODE = 4107

        /*
         * Stepsy = 15 seconds.
         *
         * Use 10 seconds here as a compromise between
         * vehicle detection responsiveness and battery.
         *
         * Google Play Services may still batch/throttle updates.
         */
        private const val UPDATE_INTERVAL_MS = 10_000L

        private const val MIN_CONFIDENCE = 60

        /*
         * Faster vehicle blocking than pedestrian release.
         */
        private const val VEHICLE_STABILITY_MS = 8_000L
        private const val PEDESTRIAN_STABILITY_MS = 10_000L
        private const val STILL_STABILITY_MS = 8_000L
        private const val UNKNOWN_STABILITY_MS = 8_000L

        private const val ACTIVITY_STALE_AFTER_MS =
            30_000L
    }
}