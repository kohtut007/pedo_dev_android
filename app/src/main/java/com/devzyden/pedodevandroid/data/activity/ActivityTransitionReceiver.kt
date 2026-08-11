package com.devzyden.pedodevandroid.data.activity

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.devzyden.pedodevandroid.data.step.StepDataStore
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ActivityTransitionReceiver :
    BroadcastReceiver() {

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {

        if (
            !ActivityTransitionResult
                .hasResult(intent)
        ) {
            return
        }

        val result =
            ActivityTransitionResult
                .extractResult(intent)
                ?: return

        val pendingResult =
            goAsync()

        CoroutineScope(
            SupervisorJob() +
                    Dispatchers.IO,
        ).launch {

            try {

                val store =
                    StepDataStore(
                        context.applicationContext,
                    )

                result.transitionEvents
                    .forEach { event ->

                        val activity =
                            ActivityMotionState
                                .fromDetectedActivity(
                                    event.activityType,
                                )

                        when (
                            event.transitionType
                        ) {

                            ActivityTransition
                                .ACTIVITY_TRANSITION_ENTER -> {

                                store.updateActivityState(
                                    activity,
                                )
                            }

                            ActivityTransition
                                .ACTIVITY_TRANSITION_EXIT -> {

                                store.clearActivityStateIf(
                                    activity,
                                )
                            }
                        }
                    }

            } finally {

                pendingResult.finish()
            }
        }
    }
}