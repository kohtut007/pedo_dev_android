package com.devzyden.pedodevandroid.data.activity

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity

class VehicleActivityFilter(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    @Volatile
    var isVehicleMovement: Boolean = false
        private set

    @Volatile
    var lastVehicleConfidence: Int = 0
        private set

    @Volatile
    var lastOnFootConfidence: Int = 0
        private set

    private var receiver:
            BroadcastReceiver? = null

    private var pendingIntent:
            PendingIntent? = null

    private var started = false

    private var consecutiveVehicleSamples = 0

    private var lastVehicleSampleAt = 0L

    fun start() {

        if (started) {
            return
        }

        /*
         * Vehicle filtering is optional.
         *
         * If Google Play Services isn't available,
         * NEVER block normal step counting.
         */
        if (!hasGooglePlayServices()) {

            Log.d(
                TAG,
                "Google Play Services unavailable; vehicle filter disabled.",
            )

            resetVehicleState()

            return
        }

        if (!hasActivityPermission()) {

            Log.d(
                TAG,
                "Activity Recognition permission missing; vehicle filter disabled.",
            )

            resetVehicleState()

            return
        }

        registerReceiver()

        requestActivityUpdates()

        started = true
    }

    fun stop() {

        pendingIntent?.let { callback ->

            runCatching {

                ActivityRecognition
                    .getClient(appContext)
                    .removeActivityUpdates(
                        callback,
                    )
            }

            callback.cancel()
        }

        pendingIntent = null

        receiver?.let { activityReceiver ->

            runCatching {

                appContext.unregisterReceiver(
                    activityReceiver,
                )
            }
        }

        receiver = null
        started = false

        resetVehicleState()
    }

    private fun registerReceiver() {

        if (receiver != null) {
            return
        }

        val activityReceiver =
            object : BroadcastReceiver() {

                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {

                    if (
                        !ActivityRecognitionResult
                            .hasResult(intent)
                    ) {
                        return
                    }

                    val result =
                        ActivityRecognitionResult
                            .extractResult(intent)
                            ?: return

                    processActivities(
                        result.probableActivities,
                    )
                }
            }

        val filter =
            IntentFilter(
                ACTION_ACTIVITY_UPDATE,
            )

        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.TIRAMISU
        ) {

            appContext.registerReceiver(
                activityReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED,
            )

        } else {

            @Suppress("DEPRECATION")
            appContext.registerReceiver(
                activityReceiver,
                filter,
            )
        }

        receiver = activityReceiver
    }

    @SuppressLint("MissingPermission")
    private fun requestActivityUpdates() {

        val intent =
            Intent(
                ACTION_ACTIVITY_UPDATE,
            ).apply {

                setPackage(
                    appContext.packageName,
                )
            }

        val flags =
            PendingIntent.FLAG_UPDATE_CURRENT or
                    if (
                        Build.VERSION.SDK_INT >=
                        Build.VERSION_CODES.S
                    ) {
                        PendingIntent.FLAG_MUTABLE
                    } else {
                        0
                    }

        val callback =
            PendingIntent.getBroadcast(
                appContext,
                REQUEST_CODE,
                intent,
                flags,
            )

        pendingIntent = callback

        ActivityRecognition
            .getClient(appContext)
            .requestActivityUpdates(
                UPDATE_INTERVAL_MS,
                callback,
            )
            .addOnSuccessListener {

                Log.d(
                    TAG,
                    "Vehicle activity filter active.",
                )
            }
            .addOnFailureListener { error ->

                /*
                 * Critical:
                 * Failure here must NEVER stop
                 * normal step counting.
                 */
                resetVehicleState()

                Log.w(
                    TAG,
                    "Vehicle filtering unavailable.",
                    error,
                )
            }
    }

    private fun processActivities(
        activities: List<DetectedActivity>,
    ) {

        val vehicleConfidence =
            activities
                .filter {
                    it.type ==
                            DetectedActivity.IN_VEHICLE ||
                            it.type ==
                            DetectedActivity.ON_BICYCLE
                }
                .maxOfOrNull {
                    it.confidence
                }
                ?: 0

        val onFootConfidence =
            activities
                .filter {
                    it.type ==
                            DetectedActivity.ON_FOOT ||
                            it.type ==
                            DetectedActivity.WALKING ||
                            it.type ==
                            DetectedActivity.RUNNING
                }
                .maxOfOrNull {
                    it.confidence
                }
                ?: 0

        lastVehicleConfidence =
            vehicleConfidence

        lastOnFootConfidence =
            onFootConfidence

        Log.d(
            TAG,
            "vehicle=$vehicleConfidence onFoot=$onFootConfidence blocked=$isVehicleMovement",
        )

        /*
         * Vehicle wins when both activities have
         * high confidence.
         *
         * This is intentional because Google notes
         * classifications can overlap.
         */
        if (
            vehicleConfidence >=
            VERY_HIGH_VEHICLE_CONFIDENCE
        ) {

            setVehicleBlocked()

            return
        }

        if (
            vehicleConfidence >=
            VEHICLE_CONFIDENCE
        ) {

            processVehicleCandidate()

            return
        }

        /*
         * Fast exit:
         *
         * Once real walking/on-foot is confidently
         * detected, remove vehicle block immediately.
         *
         * This prevents losing the first walking
         * steps after leaving a bus/ferry.
         */
        if (
            onFootConfidence >=
            ON_FOOT_CONFIDENCE
        ) {

            clearVehicleBlocked()

            return
        }

        /*
         * IMPORTANT:
         *
         * STILL / UNKNOWN / TILTING do NOTHING.
         *
         * Example:
         * Bus stops at traffic light -> STILL.
         * We must not incorrectly decide the user
         * left the vehicle.
         */
    }

    private fun processVehicleCandidate() {

        val now =
            System.currentTimeMillis()

        if (
            lastVehicleSampleAt == 0L ||
            now - lastVehicleSampleAt >
            VEHICLE_SAMPLE_RESET_MS
        ) {

            consecutiveVehicleSamples = 1

        } else {

            consecutiveVehicleSamples += 1
        }

        lastVehicleSampleAt = now

        if (
            consecutiveVehicleSamples >=
            REQUIRED_VEHICLE_SAMPLES
        ) {

            setVehicleBlocked()
        }
    }

    private fun setVehicleBlocked() {

        if (!isVehicleMovement) {

            Log.d(
                TAG,
                "Vehicle movement BLOCKED.",
            )
        }

        isVehicleMovement = true

        consecutiveVehicleSamples =
            REQUIRED_VEHICLE_SAMPLES
    }

    private fun clearVehicleBlocked() {

        if (isVehicleMovement) {

            Log.d(
                TAG,
                "Vehicle movement CLEARED by on-foot activity.",
            )
        }

        isVehicleMovement = false

        consecutiveVehicleSamples = 0
        lastVehicleSampleAt = 0L
    }

    private fun resetVehicleState() {

        isVehicleMovement = false

        lastVehicleConfidence = 0
        lastOnFootConfidence = 0

        consecutiveVehicleSamples = 0
        lastVehicleSampleAt = 0L
    }

    private fun hasActivityPermission():
            Boolean {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.Q
        ) {
            return true
        }

        return ContextCompat
            .checkSelfPermission(
                appContext,
                Manifest.permission.ACTIVITY_RECOGNITION,
            ) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun hasGooglePlayServices():
            Boolean {

        return GoogleApiAvailability
            .getInstance()
            .isGooglePlayServicesAvailable(
                appContext,
            ) ==
                ConnectionResult.SUCCESS
    }

    companion object {

        private const val TAG =
            "PedoVehicleFilter"

        private const val ACTION_ACTIVITY_UPDATE =
            "com.devzyden.pedodevandroid.ACTIVITY_UPDATE"

        private const val REQUEST_CODE =
            4401

        private const val UPDATE_INTERVAL_MS =
            15_000L

        /*
         * One extremely confident vehicle result
         * is enough to block.
         */
        private const val VERY_HIGH_VEHICLE_CONFIDENCE =
            85

        /*
         * Otherwise require consecutive samples.
         */
        private const val VEHICLE_CONFIDENCE =
            70

        private const val ON_FOOT_CONFIDENCE =
            65

        private const val REQUIRED_VEHICLE_SAMPLES =
            2

        private const val VEHICLE_SAMPLE_RESET_MS =
            45_000L
    }
}