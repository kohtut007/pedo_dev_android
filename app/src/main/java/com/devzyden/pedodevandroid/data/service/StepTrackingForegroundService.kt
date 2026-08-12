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
import com.devzyden.pedodevandroid.data.activity.VehicleActivityFilter
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.step.StepDataStore
import com.devzyden.pedodevandroid.data.step.StepDebugInfo
import com.devzyden.pedodevandroid.data.step.StepSensorTracker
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

    private lateinit var vehicleActivityFilter:
            VehicleActivityFilter

    private lateinit var trackingPreference:
            TrackingPreference

    private var currentSteps =
        0

    private var currentStatus =
        "Starting step tracking…"

    private var debugInfo =
        StepDebugInfo()

    override fun onCreate() {
        super.onCreate()

        createNotificationChannel()

        stepDataStore =
            StepDataStore(
                applicationContext,
            )

        vehicleActivityFilter =
            VehicleActivityFilter(
                applicationContext,
            )

        stepSensorTracker =
            StepSensorTracker(
                context =
                    applicationContext,
                stepDataStore =
                    stepDataStore,
                shouldRejectMovement = {
                    vehicleActivityFilter
                        .isVehicleMovement
                },
                listener =
                    this,
            )

        trackingPreference =
            TrackingPreference(
                applicationContext,
            )

        /*
         * Promote immediately.
         *
         * Sensor setup must not delay foreground promotion.
         */
        startAsForeground(
            steps = 0,
            status =
                "Starting step tracking…",
        )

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

        serviceScope.launch {

            stepDataStore.ensureToday()

            currentSteps =
                stepDataStore.getSteps()

            updateNotification(
                steps =
                    currentSteps,
                status =
                    currentStatus,
            )
        }

        /*
         * Optional negative vehicle filter.
         *
         * Failure must not prevent step counting.
         */
        vehicleActivityFilter.start()

        /*
         * Primary step engine.
         */
        val sensorStarted =
            stepSensorTracker.start()

        if (sensorStarted) {

            currentStatus =
                "Step tracking active"

        } else {

            currentStatus =
                "Step sensor registration failed"
        }

        updateNotification(
            steps =
                currentSteps,
            status =
                currentStatus,
        )

        /*
         * Same recovery intent as Stepsy:
         * request restart if Android later kills service.
         *
         * This is still best-effort, not a guarantee
         * against OEM force-stop behavior.
         */
        return START_STICKY
    }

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
            steps =
                currentSteps,
            status =
                currentStatus,
        )
    }

    override fun onStatusChanged(
        message: String,
    ) {

        currentStatus =
            message

        updateNotification(
            steps =
                currentSteps,
            status =
                currentStatus,
        )
    }

    override fun onSensorUnavailable() {

        currentStatus =
            "Step sensor unavailable"

        updateNotification(
            steps =
                currentSteps,
            status =
                currentStatus,
        )
    }

    override fun onDebugInfo(
        info: StepDebugInfo,
    ) {

        debugInfo =
            info

        updateNotification(
            steps =
                currentSteps,
            status =
                currentStatus,
        )
    }

    private fun observeStepState() {

        serviceScope.launch {

            stepDataStore
                .stepState
                .collectLatest { state ->

                    currentSteps =
                        state.steps

                    updateNotification(
                        steps =
                            currentSteps,
                        status =
                            currentStatus,
                    )
                }
        }
    }

    private fun stopTracking() {

        trackingPreference.trackingEnabled =
            false

        vehicleActivityFilter.stop()

        stepSensorTracker.stop()

        stopForeground(
            STOP_FOREGROUND_REMOVE,
        )

        stopSelf()
    }

    override fun onDestroy() {

        vehicleActivityFilter.stop()

        stepSensorTracker.release()

        serviceScope.cancel()

        super.onDestroy()
    }

    override fun onBind(
        intent: Intent?,
    ): IBinder? =
        null

    private fun startAsForeground(
        steps: Int,
        status: String,
    ) {

        val notification =
            buildNotification(
                steps =
                    steps,
                status =
                    status,
            )

        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.Q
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

        val manager =
            getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager

        manager.notify(
            NOTIFICATION_ID,
            buildNotification(
                steps =
                    steps,
                status =
                    status,
            ),
        )
    }

    private fun buildNotification(
        steps: Int,
        status: String,
    ): Notification {

        val safeSteps =
            steps.coerceAtLeast(0)

        val formatted =
            NumberFormat
                .getIntegerInstance()
                .format(
                    safeSteps,
                )

        val title =
            "$formatted / 8,000 steps"

        val normalText =
            when {

                safeSteps >= DAILY_GOAL -> {
                    "Daily goal reached"
                }

                else -> {
                    status
                }
            }

        val expandedText =
            if (DEBUG_SENSOR_NOTIFICATION) {

                buildDebugText(
                    title =
                        title,
                    status =
                        normalText,
                )

            } else {

                "$title\n$normalText"
            }

        return NotificationCompat
            .Builder(
                this,
                CHANNEL_ID,
            )
            .setSmallIcon(
                R.drawable.ic_steps_24,
            )
            .setContentTitle(
                title,
            )
            .setContentText(
                normalText,
            )
            .setStyle(
                NotificationCompat
                    .BigTextStyle()
                    .bigText(
                        expandedText,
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
                NotificationCompat
                    .CATEGORY_STATUS,
            )
            .setPriority(
                NotificationCompat
                    .PRIORITY_LOW,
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

    private fun buildDebugText(
        title: String,
        status: String,
    ): String {

        return buildString {

            append(title)

            append("\n")
            append(status)

            append("\n\n")
            append("DEBUG")

            append("\nRegistered: ")
            append(
                debugInfo.registered,
            )

            append("\nSensor: ")
            append(
                debugInfo.sensorName,
            )

            append("\nVendor: ")
            append(
                debugInfo.sensorVendor,
            )

            append("\nRaw: ")
            append(
                debugInfo.rawCounter
                    ?: "-",
            )

            append("\nPrevious: ")
            append(
                debugInfo.previousCounter
                    ?: "-",
            )

            append("\nDelta: ")
            append(
                debugInfo.rawDelta,
            )

            append("\nAccepted: ")
            append(
                debugInfo.acceptedDelta,
            )

            append("\nVehicle blocked: ")
            append(
                debugInfo.vehicleBlocked,
            )

            append("\nTotal: ")
            append(
                debugInfo.totalSteps,
            )

            append("\nInfo: ")
            append(
                debugInfo.status,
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

        val manager =
            getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager

        val channel =
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager
                    .IMPORTANCE_LOW,
            ).apply {

                description =
                    "Daily step tracking status"

                setShowBadge(
                    false,
                )
            }

        manager.createNotificationChannel(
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

            ContextCompat
                .startForegroundService(
                    context,
                    intent,
                )
        }
    }
}