package com.devzyden.pedodevandroid.data.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.devzyden.pedodevandroid.R
import com.devzyden.pedodevandroid.data.activity.ActivityTransitionManager
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.step.StepDataStore
import com.devzyden.pedodevandroid.data.step.StepDebugInfo
import com.devzyden.pedodevandroid.data.step.StepSensorTracker
import com.devzyden.pedodevandroid.data.step.StepValidationMode
import com.devzyden.pedodevandroid.ui.home.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.NumberFormat

class StepTrackingForegroundService :
    Service(),
    StepSensorTracker.Listener {

    private val serviceScope =
        CoroutineScope(
            SupervisorJob() +
                    Dispatchers.Main.immediate,
        )

    private lateinit var stepDataStore:
            StepDataStore

    private lateinit var stepSensorTracker:
            StepSensorTracker

    private lateinit var activityTransitionManager:
            ActivityTransitionManager

    private lateinit var trackingPreference:
            TrackingPreference

    private var currentSteps =
        0

    private var currentStatus =
        "Step tracking active"

    private var debugInfo =
        StepDebugInfo()

    override fun onCreate() {
        super.onCreate()

        stepDataStore =
            StepDataStore(
                applicationContext,
            )

        stepSensorTracker =
            StepSensorTracker(
                context = applicationContext,
                stepDataStore = stepDataStore,
                listener = this,
            )

        activityTransitionManager =
            ActivityTransitionManager(
                applicationContext,
            )

        trackingPreference =
            TrackingPreference(
                applicationContext,
            )

        createNotificationChannel()

        observeStepState()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {

        if (
            intent?.action ==
            ACTION_STOP
        ) {

            stopTracking()

            return START_NOT_STICKY
        }

        trackingPreference.trackingEnabled =
            true

        startAsForeground(
            steps = currentSteps,
            status = "Starting step tracking…",
        )

        serviceScope.launch {

            stepDataStore.ensureToday()

            currentSteps =
                stepDataStore.getSteps()

            updateNotification(
                steps = currentSteps,
                status = currentStatus,
            )
        }

        startActivityValidation()

        startStepSensorTracking()

        return START_STICKY
    }

    override fun onDestroy() {

        activityTransitionManager.stop()

        stepSensorTracker.release()

        serviceScope.cancel()

        super.onDestroy()
    }

    override fun onBind(
        intent: Intent?,
    ): IBinder? =
        null

    override fun onStepsChanged(
        steps: Int,
    ) {

        currentSteps =
            steps

        currentStatus =
            if (
                steps >= DAILY_GOAL
            ) {
                "Daily step goal reached"
            } else {
                "Step tracking active"
            }

        updateNotification(
            steps = currentSteps,
            status = currentStatus,
        )
    }

    override fun onStatusChanged(
        message: String,
    ) {

        currentStatus =
            message

        updateNotification(
            steps = currentSteps,
            status = currentStatus,
        )
    }

    override fun onSensorUnavailable() {

        currentStatus =
            "Step sensor unavailable"

        updateNotification(
            steps = currentSteps,
            status = currentStatus,
        )
    }

    override fun onDebugInfo(
        info: StepDebugInfo,
    ) {

        debugInfo =
            info

        updateNotification(
            steps = currentSteps,
            status = currentStatus,
        )
    }

    private fun startActivityValidation() {

        if (
            !activityTransitionManager
                .isGooglePlayServicesAvailable()
        ) {

            serviceScope.launch {

                stepDataStore.setValidationMode(
                    StepValidationMode
                        .STEP_COUNTER_FALLBACK,
                )

                currentStatus =
                    "Step tracking active"

                updateNotification(
                    steps = currentSteps,
                    status = currentStatus,
                )
            }

            return
        }

        serviceScope.launch {

            stepDataStore.setValidationMode(
                StepValidationMode
                    .ACTIVITY_TRANSITION,
            )
        }

        activityTransitionManager.start(
            onSuccess = {

                currentStatus =
                    "Activity validation active"

                updateNotification(
                    steps = currentSteps,
                    status = currentStatus,
                )
            },
            onError = {

                serviceScope.launch {

                    stepDataStore.setValidationMode(
                        StepValidationMode
                            .STEP_COUNTER_FALLBACK,
                    )

                    currentStatus =
                        "Step tracking active"

                    updateNotification(
                        steps = currentSteps,
                        status = currentStatus,
                    )
                }
            },
        )
    }

    private fun startStepSensorTracking() {

        val started =
            stepSensorTracker.start()

        if (!started) {

            currentStatus =
                "Step sensor unavailable"

            updateNotification(
                steps = currentSteps,
                status = currentStatus,
            )
        }
    }

    private fun observeStepState() {

        serviceScope.launch {

            stepDataStore
                .stepState
                .collectLatest { state ->

                    currentSteps =
                        state.steps

                    updateNotification(
                        steps = currentSteps,
                        status = currentStatus,
                    )
                }
        }
    }

    private fun stopTracking() {

        trackingPreference.trackingEnabled =
            false

        activityTransitionManager.stop()

        stepSensorTracker.stop()

        stopForeground(
            STOP_FOREGROUND_REMOVE,
        )

        stopSelf()
    }

    private fun startAsForeground(
        steps: Int,
        status: String,
    ) {

        val notification =
            buildNotification(
                steps = steps,
                status = status,
            )

        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {

            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo
                    .FOREGROUND_SERVICE_TYPE_HEALTH,
            )

        } else {

            startForeground(
                NOTIFICATION_ID,
                notification,
            )
        }
    }

    private fun updateNotification(
        steps: Int,
        status: String,
    ) {

        val notificationManager =
            getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager

        notificationManager.notify(
            NOTIFICATION_ID,
            buildNotification(
                steps = steps,
                status = status,
            ),
        )
    }

    private fun buildNotification(
        steps: Int,
        status: String,
    ): Notification {

        val safeSteps =
            steps.coerceAtLeast(0)

        val formattedSteps =
            NumberFormat
                .getIntegerInstance()
                .format(
                    safeSteps,
                )

        val contentTitle =
            "$formattedSteps / 8,000 steps"

        val contentText =
            when {

                safeSteps >= DAILY_GOAL -> {
                    "Goal reached. Spin is ready."
                }

                status.isBlank() -> {
                    "Step tracking active"
                }

                else -> {
                    status
                }
            }

        val notificationBody =
            if (DEBUG_SENSOR_NOTIFICATION) {
                buildDebugNotificationText(
                    contentTitle = contentTitle,
                    contentText = contentText,
                )
            } else {
                "$contentTitle\n$contentText"
            }

        return NotificationCompat.Builder(
            this,
            CHANNEL_ID,
        )
            .setSmallIcon(
                R.drawable.ic_steps_24,
            )
            .setContentTitle(
                contentTitle,
            )
            .setContentText(
                contentText,
            )
            .setStyle(
                NotificationCompat
                    .BigTextStyle()
                    .bigText(
                        notificationBody,
                    ),
            )
            .setProgress(
                DAILY_GOAL,
                safeSteps.coerceAtMost(
                    DAILY_GOAL,
                ),
                false,
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(
                NotificationCompat.CATEGORY_STATUS,
            )
            .setPriority(
                NotificationCompat.PRIORITY_LOW,
            )
            .setContentIntent(
                openAppPendingIntent(),
            )
            .addAction(
                0,
                "Stop",
                stopPendingIntent(),
            )
            .build()
    }

    private fun buildDebugNotificationText(
        contentTitle: String,
        contentText: String,
    ): String {

        return buildString {

            append(
                contentTitle,
            )

            append("\n")
            append(
                contentText,
            )

            append("\n\n")
            append(
                "DEBUG SENSOR INFO",
            )

            append("\n")
            append(
                "Registered: ${debugInfo.registered}",
            )

            append("\n")
            append(
                "Sensor: ${debugInfo.sensorName}",
            )

            append("\n")
            append(
                "Raw: ${debugInfo.rawCounter ?: "-"}",
            )

            append("\n")
            append(
                "Prev: ${debugInfo.previousCounter ?: "-"}",
            )

            append("\n")
            append(
                "Delta: ${debugInfo.rawDelta}",
            )

            append("\n")
            append(
                "Mode: ${debugInfo.validationMode}",
            )

            append("\n")
            append(
                "Accepted: ${debugInfo.acceptedDelta}",
            )

            append("\n")
            append(
                "Total: ${debugInfo.totalSteps}",
            )

            append("\n")
            append(
                "Info: ${debugInfo.status}",
            )
        }
    }

    private fun openAppPendingIntent():
            PendingIntent {

        val intent =
            Intent(
                this,
                MainActivity::class.java,
            ).apply {

                flags =
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

        return PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun stopPendingIntent():
            PendingIntent {

        val intent =
            Intent(
                this,
                StepTrackingForegroundService::class.java,
            ).apply {

                action =
                    ACTION_STOP
            }

        return PendingIntent.getService(
            this,
            REQUEST_STOP_SERVICE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createNotificationChannel() {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.O
        ) {
            return
        }

        val channel =
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager
                    .IMPORTANCE_LOW,
            ).apply {

                description =
                    "Shows daily step tracking progress."

                setShowBadge(
                    false,
                )
            }

        val notificationManager =
            getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager

        notificationManager.createNotificationChannel(
            channel,
        )
    }

    companion object {

        private const val CHANNEL_ID =
            "daily_step_tracking"

        private const val CHANNEL_NAME =
            "Daily step tracking"

        private const val NOTIFICATION_ID =
            8_000

        private const val DAILY_GOAL =
            8_000

        private const val ACTION_STOP =
            "com.devzyden.pedodevandroid.action.STOP_STEP_TRACKING"

        private const val REQUEST_OPEN_APP =
            1001

        private const val REQUEST_STOP_SERVICE =
            1002

        /*
         * Keep true only for MI/Xiaomi debugging.
         *
         * Set false before production/release.
         */
        private const val DEBUG_SENSOR_NOTIFICATION =
            true

        fun start(
            context: Context,
        ) {

            val intent =
                Intent(
                    context,
                    StepTrackingForegroundService::class.java,
                )

            ContextCompat.startForegroundService(
                context,
                intent,
            )
        }
    }
}