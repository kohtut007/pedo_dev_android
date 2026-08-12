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
import kotlin.math.roundToInt

class StepSensorTracker(
    context: Context,
    private val stepDataStore: StepDataStore,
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

    private var started =
        false

    fun start(): Boolean {

        if (started) {
            return true
        }

        val sensor =
            stepCounter
                ?: run {

                    listener.onDebugInfo(
                        StepDebugInfo(
                            registered = false,
                            sensorName = "STEP_COUNTER unavailable",
                            status = "Step counter unavailable",
                        ),
                    )

                    listener.onSensorUnavailable()

                    return false
                }

        started =
            sensorManager.registerListener(
                this,
                sensor,
                SensorManager.SENSOR_DELAY_NORMAL,
            )

        Log.d(
            TAG,
            """
            STEP_COUNTER registration
            sensor=${sensor.name}
            vendor=${sensor.vendor}
            registered=$started
            wakeUp=${sensor.isWakeUpSensor}
            """.trimIndent(),
        )

        listener.onDebugInfo(
            StepDebugInfo(
                registered = started,
                sensorName = sensor.name,
                status =
                    if (started) {
                        "Waiting for sensor event"
                    } else {
                        "Sensor registration failed"
                    },
            ),
        )

        if (started) {

            scope.launch {

                stepDataStore.ensureToday()

                listener.onStepsChanged(
                    stepDataStore.getSteps(),
                )
            }

            listener.onStatusChanged(
                "Step tracking active",
            )
        } else {

            listener.onSensorUnavailable()
        }

        return started
    }

    fun stop() {

        if (!started) {
            return
        }

        sensorManager.unregisterListener(
            this,
        )

        started =
            false

        listener.onDebugInfo(
            StepDebugInfo(
                registered = false,
                sensorName =
                    stepCounter?.name
                        ?: "Unknown",
                status = "Sensor stopped",
            ),
        )
    }

    fun release() {

        stop()

        scope.cancel()
    }

    fun isSupported(): Boolean =
        stepCounter != null

    override fun onSensorChanged(
        event: SensorEvent,
    ) {

        Log.d(
            TAG,
            "event type=${event.sensor.type}, value=${event.values.firstOrNull()}",
        )

        if (
            event.sensor.type !=
            Sensor.TYPE_STEP_COUNTER
        ) {
            return
        }

        if (event.values.isEmpty()) {
            return
        }

        processCounter(
            currentCounter =
                event.values[0],
        )
    }

    private fun processCounter(
        currentCounter: Float,
    ) {

        scope.launch {

            stepDataStore.ensureToday()

            val validationMode =
                stepDataStore.getValidationMode()

            val previousCounter =
                stepDataStore.getLastCounterValue()

            if (previousCounter == null) {

                stepDataStore.setLastCounterValue(
                    currentCounter,
                )

                listener.onDebugInfo(
                    StepDebugInfo(
                        registered = started,
                        sensorName =
                            stepCounter?.name
                                ?: "Unknown",
                        rawCounter = currentCounter,
                        previousCounter = null,
                        rawDelta = 0,
                        validationMode = validationMode.name,
                        acceptedDelta = 0,
                        totalSteps = stepDataStore.getSteps(),
                        status = "Raw baseline initialized",
                    ),
                )

                listener.onStatusChanged(
                    "Step counter ready",
                )

                return@launch
            }

            if (
                currentCounter <
                previousCounter
            ) {

                stepDataStore.setLastCounterValue(
                    currentCounter,
                )

                listener.onDebugInfo(
                    StepDebugInfo(
                        registered = started,
                        sensorName =
                            stepCounter?.name
                                ?: "Unknown",
                        rawCounter = currentCounter,
                        previousCounter = previousCounter,
                        rawDelta = 0,
                        validationMode = validationMode.name,
                        acceptedDelta = 0,
                        totalSteps = stepDataStore.getSteps(),
                        status = "Counter reset detected",
                    ),
                )

                listener.onStatusChanged(
                    "Step counter reset",
                )

                return@launch
            }

            val rawDelta =
                (
                        currentCounter -
                                previousCounter
                        )
                    .roundToInt()
                    .coerceAtLeast(0)

            stepDataStore.setLastCounterValue(
                currentCounter,
            )

            if (rawDelta <= 0) {

                listener.onDebugInfo(
                    StepDebugInfo(
                        registered = started,
                        sensorName =
                            stepCounter?.name
                                ?: "Unknown",
                        rawCounter = currentCounter,
                        previousCounter = previousCounter,
                        rawDelta = 0,
                        validationMode = validationMode.name,
                        acceptedDelta = 0,
                        totalSteps = stepDataStore.getSteps(),
                        status = "No raw step delta",
                    ),
                )

                return@launch
            }

            if (
                rawDelta >
                MAX_RAW_DELTA
            ) {

                listener.onDebugInfo(
                    StepDebugInfo(
                        registered = started,
                        sensorName =
                            stepCounter?.name
                                ?: "Unknown",
                        rawCounter = currentCounter,
                        previousCounter = previousCounter,
                        rawDelta = rawDelta,
                        validationMode = validationMode.name,
                        acceptedDelta = 0,
                        totalSteps = stepDataStore.getSteps(),
                        status = "Unusual movement ignored",
                    ),
                )

                listener.onStatusChanged(
                    "Unusual movement ignored",
                )

                return@launch
            }

            val result =
                stepDataStore.processRawStepDelta(
                    rawDelta,
                )

            listener.onDebugInfo(
                StepDebugInfo(
                    registered = started,
                    sensorName =
                        stepCounter?.name
                            ?: "Unknown",
                    rawCounter = currentCounter,
                    previousCounter = previousCounter,
                    rawDelta = rawDelta,
                    validationMode = validationMode.name,
                    acceptedDelta = result.acceptedDelta,
                    totalSteps = result.steps,
                    status = result.status,
                ),
            )

            listener.onStepsChanged(
                result.steps,
            )

            listener.onStatusChanged(
                result.status,
            )
        }
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit

    companion object {

        private const val TAG =
            "PedoSensor"

        private const val MAX_RAW_DELTA =
            2_000
    }
}