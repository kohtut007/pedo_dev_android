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
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.devzyden.pedodevandroid.R
import com.devzyden.pedodevandroid.data.activity.VehicleActivityFilter
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.repository.StepRepository
import com.devzyden.pedodevandroid.data.step.StepCounterStateStore
import com.devzyden.pedodevandroid.data.step.StepSensorTracker
import com.devzyden.pedodevandroid.ui.home.MainActivity
import com.devzyden.pedodevandroid.util.debug.StepDiagnosticLog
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
                    Dispatchers.Default,
        )

    private lateinit var stepRepository:
            StepRepository

    private lateinit var counterStateStore:
            StepCounterStateStore

    private lateinit var vehicleActivityFilter:
            VehicleActivityFilter

    private lateinit var stepSensorTracker:
            StepSensorTracker

    private lateinit var trackingPreference:
            TrackingPreference

    private var currentSteps =
        0

    private var currentStatus =
        "Starting step tracking…"

    private var currentDebugText =
        ""

    private var lastNotificationSteps =
        -1

    private var lastNotificationStatus =
        ""

    private val serviceInstanceId =
        Integer.toHexString(
            System.identityHashCode(this),
        )

    private var notificationUpdateCount =
        0L

    private var lastNotificationLogElapsedMs =
        0L

    override fun onCreate() {

        super.onCreate()

        trackingPreference =
            TrackingPreference(
                applicationContext,
            )

        logProcessEvent(
            "serviceOnCreate=true",
        )

        stepRepository =
            StepRepository(
                applicationContext,
            )

        counterStateStore =
            StepCounterStateStore(
                applicationContext,
            )

        /*
         * ONE activity recognition owner only.
         *
         * No VehicleActivityMonitor.
         * No second ActivityRecognitionGate.
         */
        vehicleActivityFilter =
            VehicleActivityFilter(
                applicationContext,
            )

        stepSensorTracker =
            StepSensorTracker(
                context =
                    applicationContext,

                repository =
                    stepRepository,

                counterStateStore =
                    counterStateStore,

                movementContext = {
                    vehicleActivityFilter
                        .snapshot()
                },

                listener =
                    this,
            )

        createNotificationChannel()

        observeTodaySteps()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {

        logProcessEvent(
            "serviceOnStartCommand=true " +
                    "intentNull=${intent == null} " +
                    "action=${intent?.action ?: "null"} " +
                    "flags=$flags startId=$startId",
        )

        if (
            intent?.action ==
            ACTION_STOP
        ) {

            stopTrackingService(
                userInitiated =
                    true,
            )

            return START_NOT_STICKY
        }

        /*
         * Foreground promotion must happen immediately.
         */
        startAsForeground()

        /*
         * Do not resurrect tracking if the user explicitly
         * disabled it.
         */
        if (
            !trackingPreference
                .trackingEnabled
        ) {

            currentStatus =
                "Step tracking disabled"

            updateNotification(
                reason =
                    "tracking_disabled",
            )

            stopForeground(
                STOP_FOREGROUND_REMOVE,
            )

            stopSelf()

            return START_NOT_STICKY
        }

        /*
         * Start activity classification BEFORE the sensor.
         *
         * The filter begins in a short HOLD/warm-up state,
         * preventing immediate unclassified deltas from being
         * credited.
         */
        vehicleActivityFilter.start()

        val started =
            stepSensorTracker.start()

        currentStatus =
            if (started) {
                "Step tracking active"
            } else {
                "Step sensor unavailable"
            }

        updateNotification(
            reason =
                "tracking_started",
        )

        if (intent == null) {
            logProcessEvent(
                "startStickyRestartWithNullIntent=true startId=$startId",
            )
        }

        return START_STICKY
    }

    override fun onDestroy() {

        /*
         * System/service destruction must NOT change
         * trackingPreference.trackingEnabled.
         *
         * That preference represents user intent.
         */
        stepSensorTracker.release()

        vehicleActivityFilter.stop()

        serviceScope.cancel()

        logProcessEvent(
            "serviceOnDestroy=true",
        )

        super.onDestroy()
    }

    override fun onTaskRemoved(
        rootIntent: Intent?,
    ) {

        logProcessEvent(
            "serviceOnTaskRemoved=true rootIntentNull=${rootIntent == null}",
        )

        super.onTaskRemoved(
            rootIntent,
        )
    }

    override fun onBind(
        intent: Intent?,
    ): IBinder? =
        null

    override fun onStepsChanged(
        steps: Int,
    ) {

        currentSteps =
            steps.coerceAtLeast(0)

        currentStatus =
            if (
                currentSteps >=
                DAILY_GOAL
            ) {
                "Daily step goal reached"
            } else {
                "Step tracking active"
            }

        updateNotification(
            reason =
                "steps_changed",
        )
    }

    override fun onStatusChanged(
        message: String,
    ) {

        currentStatus =
            message

        updateNotification(
            reason =
                "status_changed",
        )
    }

    override fun onSensorUnavailable() {

        currentStatus =
            "Step sensor unavailable"

        updateNotification(
            reason =
                "sensor_unavailable",
        )
    }

    override fun onDebugInfoChanged(
        debugText: String,
    ) {

        currentDebugText =
            debugText

        updateNotification(
            reason =
                "tracker_debug_changed",
        )
    }

    private fun observeTodaySteps() {

        serviceScope.launch {

            stepRepository
                .observeTodaySteps()
                .collectLatest { steps ->

                    currentSteps =
                        steps.coerceAtLeast(0)

                    updateNotification(
                        reason =
                            "persisted_steps_changed",
                    )
                }
        }
    }

    private fun startAsForeground() {

        val notification =
            buildNotification()

        logNotificationEvent(
            "startForeground=true notificationId=$NOTIFICATION_ID",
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

        logNotificationEvent(
            "notificationPosted=true source=startForeground " +
                    "notificationId=$NOTIFICATION_ID",
        )
    }

    private fun updateNotification(
        reason: String,
    ) {

        if (
            currentSteps == lastNotificationSteps &&
            currentStatus == lastNotificationStatus
        ) {
            return
        }

        lastNotificationSteps = currentSteps
        lastNotificationStatus = currentStatus

        val manager =
            getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager

        manager.notify(
            NOTIFICATION_ID,
            buildNotification(),
        )

        logNotificationUpdate(
            reason,
        )
    }

    private fun buildNotification():
            Notification {

        val safeSteps =
            currentSteps
                .coerceAtLeast(0)

        val formattedSteps =
            NumberFormat
                .getIntegerInstance()
                .format(
                    safeSteps,
                )

        val progressText =
            "$formattedSteps / 8,000 steps"

        val notificationTitle =
            when {

                currentStatus.contains(
                    "disabled",
                    ignoreCase = true,
                ) -> {
                    "Step tracking disabled"
                }

                currentStatus.contains(
                    "unavailable",
                    ignoreCase = true,
                ) -> {
                    "Step sensor unavailable"
                }

                else -> {
                    "Step tracking active"
                }
            }

        val expandedText =
            buildString {

                appendLine(
                    progressText,
                )

                append(
                    currentStatus,
                )

                if (
                    currentDebugText
                        .isNotBlank()
                ) {

                    appendLine()
                    appendLine()

                    append(
                        currentDebugText,
                    )
                }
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
                notificationTitle,
            )
            .setContentText(
                "$progressText - $currentStatus",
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
                NotificationCompat.CATEGORY_SERVICE,
            )
            .setForegroundServiceBehavior(
                NotificationCompat
                    .FOREGROUND_SERVICE_IMMEDIATE,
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

    private fun stopTrackingService(
        userInitiated: Boolean,
    ) {

        logNotificationEvent(
            "stopRequested=true userInitiated=$userInitiated",
        )

        if (userInitiated) {

            /*
             * Important for notification Stop.
             *
             * Prevent WorkManager from bringing tracking back
             * after the user intentionally stopped it.
             */
            trackingPreference
                .trackingEnabled =
                false
        }

        stepSensorTracker.stop()

        vehicleActivityFilter.stop()

        stopForeground(
            STOP_FOREGROUND_REMOVE,
        )

        stopSelf()
    }

    private fun logNotificationEvent(
        event: String,
    ) {

        StepDiagnosticLog.d(
            context = this,
            tag = STEP_NOTIFICATION_TAG,
            message = "$event ${diagnosticContext()}",
        )
    }

    private fun logProcessEvent(
        event: String,
    ) {

        StepDiagnosticLog.d(
            context = this,
            tag = STEP_PROCESS_TAG,
            message = "$event ${diagnosticContext()}",
        )
    }

    private fun logNotificationUpdate(
        reason: String,
    ) {
        notificationUpdateCount +=
            1L

        val nowElapsedMs =
            SystemClock.elapsedRealtime()

        val shouldLog =
            notificationUpdateCount <= 2L ||
                    nowElapsedMs - lastNotificationLogElapsedMs >=
                    NOTIFICATION_LOG_INTERVAL_MS

        if (!shouldLog) {
            return
        }

        lastNotificationLogElapsedMs =
            nowElapsedMs

        logNotificationEvent(
            "notificationUpdateCalled=true " +
                    "updateCount=$notificationUpdateCount " +
                    "notificationId=$NOTIFICATION_ID reason=$reason",
        )
    }

    private fun diagnosticContext(): String {

        val trackingEnabled =
            if (
                this::trackingPreference
                    .isInitialized
            ) {
                trackingPreference
                    .trackingEnabled
            } else {
                false
            }

        return "trackingEnabled=$trackingEnabled " +
                "manufacturer=${Build.MANUFACTURER} " +
                "serviceInstance=$serviceInstanceId"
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

        return PendingIntent
            .getActivity(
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

        return PendingIntent
            .getService(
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

        val manager =
            getSystemService(
                Context.NOTIFICATION_SERVICE,
            ) as NotificationManager

        manager.createNotificationChannel(
            channel,
        )
    }

    companion object {

        private const val STEP_PROCESS_TAG =
            "STEP_PROCESS"

        private const val STEP_NOTIFICATION_TAG =
            "STEP_NOTIFICATION"

        private const val NOTIFICATION_LOG_INTERVAL_MS =
            30_000L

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

        fun start(
            context: Context,
        ) {

            val intent =
                Intent(
                    context,
                    StepTrackingForegroundService::class.java,
                )

            androidx.core.content.ContextCompat
                .startForegroundService(
                    context,
                    intent,
                )
        }

        fun stop(
            context: Context,
        ) {

            val intent =
                Intent(
                    context,
                    StepTrackingForegroundService::class.java,
                ).apply {

                    action =
                        ACTION_STOP
                }

            context.startService(
                intent,
            )
        }
    }
}
