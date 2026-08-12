package com.devzyden.pedodevandroid.data.step

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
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
    private val stepDataStore: StepDataStore,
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

        fun onDebugInfo(
            info: StepDebugInfo,
        )
    }

    private val sensorManager =
        context.applicationContext
            .getSystemService(
                Context.SENSOR_SERVICE,
            ) as SensorManager

    private val stepCounter =
        sensorManager.getDefaultSensor(
            Sensor.TYPE_STEP_COUNTER,
        )

    private val scope =
        CoroutineScope(
            SupervisorJob() +
                    Dispatchers.Default,
        )

    /*
     * Prevent multiple sensor events from racing while
     * reading/updating DataStore.
     */
    private val eventMutex =
        Mutex()

    @Volatile
    private var registered =
        false

    fun start(): Boolean {

        if (registered) {
            return true
        }

        val sensor =
            stepCounter
                ?: run {

                    listener.onDebugInfo(
                        StepDebugInfo(
                            registered = false,
                            sensorName =
                                "STEP_COUNTER unavailable",
                            status =
                                "Sensor unavailable",
                        ),
                    )

                    listener.onSensorUnavailable()

                    return false
                }

        /*
         * Stepsy-style registration:
         *
         * SENSOR_DELAY_UI
         * + 1 second max report latency.
         */
        registered =
            sensorManager.registerListener(
                this,
                sensor,
                SensorManager.SENSOR_DELAY_UI,
                MAX_REPORT_LATENCY_US,
            )

        Log.d(
            TAG,
            """
            STEP_COUNTER
            registered=$registered
            name=${sensor.name}
            vendor=${sensor.vendor}
            version=${sensor.version}
            wakeUp=${sensor.isWakeUpSensor}
            """.trimIndent(),
        )

        listener.onDebugInfo(
            StepDebugInfo(
                registered =
                    registered,
                sensorName =
                    sensor.name,
                sensorVendor =
                    sensor.vendor,
                totalSteps =
                    0,
                status =
                    if (registered) {
                        "Sensor registered"
                    } else {
                        "Sensor registration failed"
                    },
            ),
        )

        if (!registered) {

            listener.onSensorUnavailable()

            return false
        }

        scope.launch {

            stepDataStore.ensureToday()

            listener.onStepsChanged(
                stepDataStore.getSteps(),
            )
        }

        listener.onStatusChanged(
            "Step tracking active",
        )

        return true
    }

    override fun onSensorChanged(
        event: SensorEvent,
    ) {

        if (
            event.sensor.type !=
            Sensor.TYPE_STEP_COUNTER
        ) {
            return
        }

        if (event.values.isEmpty()) {
            return
        }

        val currentCounter =
            event.values[0]

        Log.d(
            TAG,
            "raw=$currentCounter",
        )

        scope.launch {

            eventMutex.withLock {

                processCounter(
                    currentCounter,
                )
            }
        }
    }

    private suspend fun processCounter(
        currentCounter: Float,
    ) {

        stepDataStore.ensureToday()

        val previousCounter =
            stepDataStore
                .getLastCounterValue()

        /*
         * First sensor event becomes baseline.
         */
        if (previousCounter == null) {

            stepDataStore
                .setLastCounterValue(
                    currentCounter,
                )

            listener.onDebugInfo(
                StepDebugInfo(
                    registered = true,
                    sensorName =
                        stepCounter?.name
                            ?: "Unknown",
                    sensorVendor =
                        stepCounter?.vendor
                            ?: "Unknown",
                    rawCounter =
                        currentCounter,
                    previousCounter =
                        null,
                    rawDelta =
                        0,
                    acceptedDelta =
                        0,
                    totalSteps =
                        stepDataStore.getSteps(),
                    vehicleBlocked =
                        false,
                    status =
                        "Baseline initialized",
                ),
            )

            listener.onStatusChanged(
                "Step counter ready",
            )

            return
        }

        /*
         * TYPE_STEP_COUNTER normally resets after reboot.
         */
        if (
            currentCounter <
            previousCounter
        ) {

            stepDataStore
                .setLastCounterValue(
                    currentCounter,
                )

            listener.onDebugInfo(
                StepDebugInfo(
                    registered = true,
                    sensorName =
                        stepCounter?.name
                            ?: "Unknown",
                    sensorVendor =
                        stepCounter?.vendor
                            ?: "Unknown",
                    rawCounter =
                        currentCounter,
                    previousCounter =
                        previousCounter,
                    totalSteps =
                        stepDataStore.getSteps(),
                    status =
                        "Counter reset detected",
                ),
            )

            return
        }

        val rawDelta =
            (
                    currentCounter -
                            previousCounter
                    )
                .roundToInt()
                .coerceAtLeast(0)

        /*
         * Always move baseline forward.
         *
         * Rejected vehicle movement must never be replayed
         * as valid walking later.
         */
        stepDataStore
            .setLastCounterValue(
                currentCounter,
            )

        if (rawDelta <= 0) {

            listener.onDebugInfo(
                StepDebugInfo(
                    registered = true,
                    sensorName =
                        stepCounter?.name
                            ?: "Unknown",
                    sensorVendor =
                        stepCounter?.vendor
                            ?: "Unknown",
                    rawCounter =
                        currentCounter,
                    previousCounter =
                        previousCounter,
                    rawDelta =
                        0,
                    acceptedDelta =
                        0,
                    totalSteps =
                        stepDataStore.getSteps(),
                    status =
                        "No step delta",
                ),
            )

            return
        }

        /*
         * Protect from broken/corrupted huge sensor jumps.
         */
        if (
            rawDelta >
            MAX_REASONABLE_RAW_DELTA
        ) {

            listener.onDebugInfo(
                StepDebugInfo(
                    registered = true,
                    sensorName =
                        stepCounter?.name
                            ?: "Unknown",
                    sensorVendor =
                        stepCounter?.vendor
                            ?: "Unknown",
                    rawCounter =
                        currentCounter,
                    previousCounter =
                        previousCounter,
                    rawDelta =
                        rawDelta,
                    acceptedDelta =
                        0,
                    totalSteps =
                        stepDataStore.getSteps(),
                    status =
                        "Unusual delta ignored",
                ),
            )

            listener.onStatusChanged(
                "Unusual movement ignored",
            )

            return
        }

        /*
         * Negative validation only.
         *
         * WALKING confirmation is NOT required.
         */
        if (shouldRejectMovement()) {

            listener.onDebugInfo(
                StepDebugInfo(
                    registered = true,
                    sensorName =
                        stepCounter?.name
                            ?: "Unknown",
                    sensorVendor =
                        stepCounter?.vendor
                            ?: "Unknown",
                    rawCounter =
                        currentCounter,
                    previousCounter =
                        previousCounter,
                    rawDelta =
                        rawDelta,
                    acceptedDelta =
                        0,
                    totalSteps =
                        stepDataStore.getSteps(),
                    vehicleBlocked =
                        true,
                    status =
                        "Vehicle movement ignored",
                ),
            )

            listener.onStatusChanged(
                "Vehicle movement ignored",
            )

            return
        }

        /*
         * Stage A:
         * raw hardware step delta is accepted.
         *
         * Stage B will add ShakeGuard here.
         */
        val updatedSteps =
            stepDataStore.addSteps(
                rawDelta,
            )

        listener.onDebugInfo(
            StepDebugInfo(
                registered = true,
                sensorName =
                    stepCounter?.name
                        ?: "Unknown",
                sensorVendor =
                    stepCounter?.vendor
                        ?: "Unknown",
                rawCounter =
                    currentCounter,
                previousCounter =
                    previousCounter,
                rawDelta =
                    rawDelta,
                acceptedDelta =
                    rawDelta,
                totalSteps =
                    updatedSteps,
                vehicleBlocked =
                    false,
                status =
                    "Steps accepted",
            ),
        )

        listener.onStepsChanged(
            updatedSteps,
        )

        listener.onStatusChanged(
            "Step tracking active",
        )
    }

    fun stop() {

        if (!registered) {
            return
        }

        sensorManager.unregisterListener(
            this,
        )

        registered =
            false

        listener.onDebugInfo(
            StepDebugInfo(
                registered = false,
                sensorName =
                    stepCounter?.name
                        ?: "Unknown",
                sensorVendor =
                    stepCounter?.vendor
                        ?: "Unknown",
                status =
                    "Sensor stopped",
            ),
        )
    }

    fun release() {

        stop()

        scope.cancel()
    }

    fun isSupported(): Boolean =
        stepCounter != null

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit

    companion object {

        private const val TAG =
            "PedoStepSensor"

        private const val MAX_REPORT_LATENCY_US =
            1_000_000

        private const val MAX_REASONABLE_RAW_DELTA =
            2_000
    }
}