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
    var isVehicleMovement: Boolean =
        false
        private set

    private var receiver:
            BroadcastReceiver? =
        null

    private var pendingIntent:
            PendingIntent? =
        null

    private var started =
        false

    private var pendingVehicleState =
        false

    private var pendingStateSince =
        0L

    fun start() {

        if (started) {
            return
        }

        /*
         * Important:
         *
         * Google Play Services is OPTIONAL.
         * China ROM must still be allowed to count steps.
         */
        if (!hasGooglePlayServices()) {

            Log.d(
                TAG,
                "Google Play Services unavailable. Vehicle filter disabled.",
            )

            isVehicleMovement =
                false

            return
        }

        if (!hasActivityPermission()) {

            Log.d(
                TAG,
                "Activity permission unavailable. Vehicle filter disabled.",
            )

            isVehicleMovement =
                false

            return
        }

        registerActivityReceiver()

        requestActivityUpdates()

        started =
            true
    }

    fun stop() {

        pendingIntent?.let { pi ->

            runCatching {

                ActivityRecognition
                    .getClient(appContext)
                    .removeActivityUpdates(
                        pi,
                    )
            }

            pi.cancel()
        }

        pendingIntent =
            null

        receiver?.let { registeredReceiver ->

            runCatching {

                appContext.unregisterReceiver(
                    registeredReceiver,
                )
            }
        }

        receiver =
            null

        started =
            false

        isVehicleMovement =
            false

        pendingVehicleState =
            false

        pendingStateSince =
            0L
    }

    private fun registerActivityReceiver() {

        if (receiver != null) {
            return
        }

        val newReceiver =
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

                    handleActivity(
                        result.mostProbableActivity,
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

        receiver =
            newReceiver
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

        val pendingIntentFlags =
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
                pendingIntentFlags,
            )

        pendingIntent =
            callback

        ActivityRecognition
            .getClient(appContext)
            .requestActivityUpdates(
                ACTIVITY_UPDATE_INTERVAL_MS,
                callback,
            )
            .addOnSuccessListener {

                Log.d(
                    TAG,
                    "Vehicle filter active",
                )
            }
            .addOnFailureListener { error ->

                /*
                 * Critical:
                 * Activity Recognition failure must NEVER
                 * stop normal step counting.
                 */
                isVehicleMovement =
                    false

                Log.w(
                    TAG,
                    "Vehicle filter unavailable: ${error.message}",
                )
            }
    }

    private fun handleActivity(
        activity: DetectedActivity,
    ) {

        if (
            activity.confidence <
            MIN_CONFIDENCE
        ) {
            return
        }

        val newVehicleState =
            when (activity.type) {

                DetectedActivity.IN_VEHICLE,
                DetectedActivity.ON_BICYCLE -> {
                    true
                }

                DetectedActivity.WALKING,
                DetectedActivity.RUNNING,
                DetectedActivity.ON_FOOT,
                DetectedActivity.STILL -> {
                    false
                }

                else -> {
                    return
                }
            }

        val now =
            System.currentTimeMillis()

        if (
            newVehicleState !=
            pendingVehicleState
        ) {

            pendingVehicleState =
                newVehicleState

            pendingStateSince =
                now

            return
        }

        if (
            newVehicleState !=
            isVehicleMovement &&
            now - pendingStateSince >=
            STABILITY_WINDOW_MS
        ) {

            isVehicleMovement =
                newVehicleState

            Log.d(
                TAG,
                "Vehicle state = $isVehicleMovement",
            )
        }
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
                Manifest.permission
                    .ACTIVITY_RECOGNITION,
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

        /*
         * Same broad strategy as Stepsy.
         */
        private const val ACTIVITY_UPDATE_INTERVAL_MS =
            15_000L

        private const val STABILITY_WINDOW_MS =
            12_000L

        private const val MIN_CONFIDENCE =
            60
    }
}