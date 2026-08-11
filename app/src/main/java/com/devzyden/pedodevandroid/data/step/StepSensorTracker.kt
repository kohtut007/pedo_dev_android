package com.devzyden.pedodevandroid.data.step

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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

                    listener.onSensorUnavailable()

                    return false
                }

        started =
            sensorManager
                .registerListener(
                    this,
                    sensor,
                    SensorManager.SENSOR_DELAY_NORMAL,
                )

        if (started) {

            scope.launch {

                stepDataStore
                    .ensureToday()

                listener.onStepsChanged(
                    stepDataStore
                        .getSteps(),
                )
            }

            listener.onStatusChanged(
                "Step tracking active",
            )
        }

        return started
    }

    fun stop() {

        if (!started) {
            return
        }

        sensorManager
            .unregisterListener(
                this,
            )

        started =
            false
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

            stepDataStore
                .ensureToday()

            val previousCounter =
                stepDataStore
                    .getLastCounterValue()

            /*
             * First reading = baseline.
             */
            if (previousCounter == null) {

                stepDataStore
                    .setLastCounterValue(
                        currentCounter,
                    )

                listener.onStatusChanged(
                    "Step counter ready",
                )

                return@launch
            }

            /*
             * Counter dropped:
             * normally device reboot/reset.
             */
            if (
                currentCounter <
                previousCounter
            ) {

                stepDataStore
                    .setLastCounterValue(
                        currentCounter,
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

            /*
             * Always advance raw baseline so rejected
             * movement cannot be replayed later.
             */
            stepDataStore
                .setLastCounterValue(
                    currentCounter,
                )

            if (rawDelta <= 0) {
                return@launch
            }

            if (
                rawDelta >
                MAX_RAW_DELTA
            ) {

                listener.onStatusChanged(
                    "Unusual movement ignored",
                )

                return@launch
            }

            val result =
                stepDataStore
                    .processRawStepDelta(
                        rawDelta,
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

        /*
         * Loose because STEP_COUNTER updates can batch.
         */
        private const val MAX_RAW_DELTA =
            2_000
    }
}