package com.devzyden.pedodevandroid.data.step

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.devzyden.pedodevandroid.data.repository.StepRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

class StepSensorTracker(
    context: Context,
    private val repository: StepRepository,
    private val counterStateStore: StepCounterStateStore,
    private val shouldRejectMovement: () -> Boolean,
    private val listener: Listener,
) : SensorEventListener {

    interface Listener {

        fun onStepsChanged(
            steps: Int,
        )

        fun onStatusChanged(
            message: String,
        )

        fun onSensorUnavailable()

        fun onDebugInfoChanged(
            debugText: String,
        )
    }

    private val appContext =
        context.applicationContext

    private val sensorManager =
        appContext.getSystemService(
            Context.SENSOR_SERVICE,
        ) as SensorManager

    private val stepCounterSensor =
        sensorManager.getDefaultSensor(
            Sensor.TYPE_STEP_COUNTER,
        )

    private val trackerScope =
        CoroutineScope(
            SupervisorJob() +
                    Dispatchers.Default,
        )

    private val eventMutex =
        Mutex()

    @Volatile
    private var started =
        false

    @Volatile
    private var registered =
        false

    @Volatile
    private var lastRawCounter:
            Float? = null

    @Volatile
    private var lastAcceptedDelta =
        0

    @Volatile
    private var lastIgnoredDelta =
        0

    @Volatile
    private var lastStatus =
        "Step tracking not started"

    fun start(): Boolean {

        if (started) {
            return registered
        }

        if (stepCounterSensor == null) {

            started = false
            registered = false

            lastStatus =
                "Step counter sensor unavailable"

            listener.onSensorUnavailable()

            notifyDebug(
                rawCounter = null,
                previousCounter = null,
                delta = 0,
                reason = "SENSOR_UNAVAILABLE",
            )

            return false
        }

        started = true

        registered =
            sensorManager.registerListener(
                this,
                stepCounterSensor,
                SensorManager.SENSOR_DELAY_UI,
                0,
            )

        if (!registered) {

            started = false

            lastStatus =
                "Step counter registration failed"

            listener.onSensorUnavailable()

            notifyDebug(
                rawCounter = null,
                previousCounter = null,
                delta = 0,
                reason = "REGISTER_FAILED",
            )

            return false
        }

        trackerScope.launch {

            val todaySteps =
                repository.getTodaySteps()

            listener.onStepsChanged(
                todaySteps,
            )

            lastStatus =
                "Waiting for the first reading"

            listener.onStatusChanged(
                lastStatus,
            )

            notifyDebug(
                rawCounter = null,
                previousCounter = null,
                delta = 0,
                reason = "REGISTERED",
            )
        }

        return true
    }

    fun stop() {

        if (!started) {
            return
        }

        sensorManager.unregisterListener(
            this,
        )

        started = false
        registered = false

        lastStatus =
            "Step tracking stopped"

        listener.onStatusChanged(
            lastStatus,
        )

        notifyDebug(
            rawCounter =
                lastRawCounter,

            previousCounter =
                lastRawCounter,

            delta =
                0,

            reason =
                "STOPPED",
        )
    }

    fun release() {

        stop()

        trackerScope.cancel()
    }

    fun isSupported(): Boolean =
        stepCounterSensor != null

    override fun onSensorChanged(
        event: SensorEvent,
    ) {

        if (
            event.sensor.type !=
            Sensor.TYPE_STEP_COUNTER
        ) {
            return
        }

        if (
            event.values.isEmpty()
        ) {
            return
        }

        val currentCounter =
            event.values[0]

        trackerScope.launch {

            eventMutex.withLock {

                processStepCounterReading(
                    currentCounter,
                )
            }
        }
    }

    private suspend fun processStepCounterReading(
        currentCounter: Float,
    ) {

        val previousCounter =
            counterStateStore
                .getLastCounterValue()

        lastRawCounter =
            currentCounter

        if (previousCounter == null) {

            counterStateStore
                .setLastCounterValue(
                    currentCounter,
                )

            lastStatus =
                "Waiting for movement"

            listener.onStatusChanged(
                lastStatus,
            )

            notifyDebug(
                rawCounter =
                    currentCounter,

                previousCounter =
                    null,

                delta =
                    0,

                reason =
                    "BASELINE_CREATED",
            )

            return
        }

        if (
            currentCounter <
            previousCounter
        ) {

            /*
             * Device reboot or sensor counter reset.
             *
             * Do not add negative delta.
             * Just create a new baseline.
             */
            counterStateStore
                .setLastCounterValue(
                    currentCounter,
                )

            lastAcceptedDelta = 0
            lastIgnoredDelta = 0

            lastStatus =
                "Step counter baseline reset"

            listener.onStatusChanged(
                lastStatus,
            )

            notifyDebug(
                rawCounter =
                    currentCounter,

                previousCounter =
                    previousCounter,

                delta =
                    0,

                reason =
                    "COUNTER_RESET",
            )

            return
        }

        val rawDelta =
            (currentCounter - previousCounter)
                .roundToInt()
                .coerceAtLeast(0)

        if (rawDelta == 0) {

            notifyDebug(
                rawCounter =
                    currentCounter,

                previousCounter =
                    previousCounter,

                delta =
                    0,

                reason =
                    "NO_DELTA",
            )

            return
        }

        /*
         * Always move baseline forward.
         *
         * Important:
         * If vehicle movement is rejected, we still update baseline
         * so vehicle vibration steps are not counted later.
         */
        counterStateStore
            .setLastCounterValue(
                currentCounter,
            )

        if (
            rawDelta >
            MAX_SAFE_DELTA
        ) {

            lastIgnoredDelta =
                rawDelta

            lastAcceptedDelta = 0

            lastStatus =
                "Large sensor jump ignored"

            listener.onStatusChanged(
                lastStatus,
            )

            notifyDebug(
                rawCounter =
                    currentCounter,

                previousCounter =
                    previousCounter,

                delta =
                    rawDelta,

                reason =
                    "LARGE_DELTA_IGNORED",
            )

            return
        }

        if (
            shouldRejectMovement()
        ) {

            lastIgnoredDelta =
                rawDelta

            lastAcceptedDelta = 0

            lastStatus =
                "Vehicle movement ignored"

            listener.onStatusChanged(
                lastStatus,
            )

            notifyDebug(
                rawCounter =
                    currentCounter,

                previousCounter =
                    previousCounter,

                delta =
                    rawDelta,

                reason =
                    "VEHICLE_REJECTED",
            )

            return
        }

        val updatedSteps =
            repository.addSteps(
                rawDelta,
            )

        lastAcceptedDelta =
            rawDelta

        lastIgnoredDelta = 0

        lastStatus =
            "Step tracking active"

        listener.onStepsChanged(
            updatedSteps,
        )

        listener.onStatusChanged(
            lastStatus,
        )

        notifyDebug(
            rawCounter =
                currentCounter,

            previousCounter =
                previousCounter,

            delta =
                rawDelta,

            reason =
                "ACCEPTED",
        )
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit

    private fun notifyDebug(
        rawCounter: Float?,
        previousCounter: Float?,
        delta: Int,
        reason: String,
    ) {

        val sensor =
            stepCounterSensor

        val debugText =
            buildString {

                appendLine("DEBUG")
                appendLine("Registered: $registered")
                appendLine(
                    "Sensor: ${
                        sensor?.name
                            ?: "none"
                    }"
                )
                appendLine(
                    "Vendor: ${
                        sensor?.vendor
                            ?: "none"
                    }"
                )
                appendLine(
                    "WakeUp: ${
                        sensor?.isWakeUpSensor
                            ?: false
                    }"
                )
                appendLine(
                    "Raw: ${
                        rawCounter
                            ?: "-"
                    }"
                )
                appendLine(
                    "Previous: ${
                        previousCounter
                            ?: "-"
                    }"
                )
                appendLine("Delta: $delta")
                appendLine("Accepted delta: $lastAcceptedDelta")
                appendLine("Ignored delta: $lastIgnoredDelta")
                appendLine("Reason: $reason")
            }

        listener.onDebugInfoChanged(
            debugText,
        )
    }

    companion object {

        /*
         * Large jumps can happen after reboot bugs,
         * bad sensor batching, or corrupted baseline.
         *
         * Keep this high enough for real daily walking recovery,
         * but low enough to avoid impossible jumps.
         */
        private const val MAX_SAFE_DELTA =
            20_000
    }
}