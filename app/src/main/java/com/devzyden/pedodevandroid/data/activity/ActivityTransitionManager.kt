package com.devzyden.pedodevandroid.data.activity

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity

class ActivityTransitionManager(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    private val client =
        ActivityRecognition.getClient(
            appContext,
        )

    @SuppressLint("MissingPermission")
    fun start(
        onSuccess: () -> Unit = {},
        onError: (Throwable) -> Unit = {},
    ) {

        client
            .requestActivityTransitionUpdates(
                buildRequest(),
                pendingIntent(),
            )
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { error ->
                onError(error)
            }
    }

    fun stop() {

        client
            .removeActivityTransitionUpdates(
                pendingIntent(),
            )
    }

    private fun buildRequest():
            ActivityTransitionRequest {

        val activities =
            listOf(
                DetectedActivity.WALKING,
                DetectedActivity.RUNNING,
                DetectedActivity.ON_FOOT,
                DetectedActivity.STILL,
                DetectedActivity.IN_VEHICLE,
                DetectedActivity.ON_BICYCLE,
            )

        val transitions =
            buildList {

                activities.forEach { type ->

                    add(
                        ActivityTransition
                            .Builder()
                            .setActivityType(
                                type,
                            )
                            .setActivityTransition(
                                ActivityTransition
                                    .ACTIVITY_TRANSITION_ENTER,
                            )
                            .build(),
                    )

                    add(
                        ActivityTransition
                            .Builder()
                            .setActivityType(
                                type,
                            )
                            .setActivityTransition(
                                ActivityTransition
                                    .ACTIVITY_TRANSITION_EXIT,
                            )
                            .build(),
                    )
                }
            }

        return ActivityTransitionRequest(
            transitions,
        )
    }

    private fun pendingIntent():
            PendingIntent {

        val intent =
            Intent(
                appContext,
                ActivityTransitionReceiver::class.java,
            )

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

        return PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            intent,
            flags,
        )
    }

    companion object {

        private const val REQUEST_CODE =
            3201
    }
}