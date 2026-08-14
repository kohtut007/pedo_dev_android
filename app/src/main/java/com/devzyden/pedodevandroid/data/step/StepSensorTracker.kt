package com.devzyden.pedodevandroid.data.step

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.devzyden.pedodevandroid.data.repository.StepRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

class StepSensorTracker(
    context: Context,
    private val repository: StepRepository,
    private val counterStateStore: StepCounterStateStore,
    private val movementContext: () -> StepMovementContext,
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

    private var pendingResolutionJob: Job? =
        null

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

    /*
     * Small temporary quarantine.
     *
     * We do NOT write these steps to Room until movement
     * classification is sufficiently safe.
     */
    private var pendingSteps =
        0

    private var pendingSinceElapsedMs =
        0L

    private var pendingContainsVehicleRisk =
        false

    fun start(): Boolean {

        if (started) {
            return registered
        }

        if (stepCounterSensor == null) {

            started =
                false

            registered =
                false

            lastStatus =
                "Step counter sensor unavailable"

            listener.onSensorUnavailable()

            notifyDebug(
                rawCounter = null,
                previousCounter = null,
                delta = 0,
                reason = "SENSOR_UNAVAILABLE",
                movement = null,
            )

            return false
        }

        clearPending()

        started =
            true

        registered =
            sensorManager.registerListener(
                this,
                stepCounterSensor,
                SensorManager.SENSOR_DELAY_UI,
                0,
            )

        if (!registered) {

            started =
                false

            lastStatus =
                "Step counter registration failed"

            listener.onSensorUnavailable()

            notifyDebug(
                rawCounter = null,
                previousCounter = null,
                delta = 0,
                reason = "REGISTER_FAILED",
                movement = null,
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
                movement = movementContext(),
            )
        }

        return true
    }

    fun stop() {

        if (!started) {
            return
        }

        /*
         * Set false before unregistering so already queued
         * SensorEvent coroutines cannot continue processing.
         */
        started =
            false

        sensorManager.unregisterListener(
            this,
        )

        registered =
            false

        clearPending()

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

            movement =
                null,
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

        if (!started) {
            return
        }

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

                if (!started) {
                    return@withLock
                }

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

            clearPending()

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

                movement =
                    movementContext(),
            )

            return
        }

        if (
            currentCounter <
            previousCounter
        ) {

            /*
             * Device reboot / hardware counter reset.
             */
            counterStateStore
                .setLastCounterValue(
                    currentCounter,
                )

            clearPending()

            lastAcceptedDelta =
                0

            lastIgnoredDelta =
                0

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

                movement =
                    movementContext(),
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

                movement =
                    movementContext(),
            )

            return
        }

        /*
         * CRITICAL:
         *
         * Always consume / advance the hardware raw counter BEFORE
         * deciding ACCEPT / HOLD / REJECT.
         *
         * Therefore rejected vehicle steps cannot leak into a
         * future walking delta.
         */
        counterStateStore
            .setLastCounterValue(
                currentCounter,
            )

        if (
            rawDelta >
            MAX_SAFE_DELTA
        ) {

            val ignored =
                rawDelta +
                        pendingSteps

            clearPending()

            lastIgnoredDelta =
                ignored

            lastAcceptedDelta =
                0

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

                movement =
                    movementContext(),
            )

            return
        }

        val movement =
            movementContext()

        when (movement.decision) {

            StepMovementDecision.REJECT -> {

                rejectVehicleDelta(
                    rawDelta =
                        rawDelta,

                    rawCounter =
                        currentCounter,

                    previousCounter =
                        previousCounter,

                    movement =
                        movement,
                )
            }

            StepMovementDecision.HOLD -> {

                holdPendingDelta(
                    rawDelta =
                        rawDelta,

                    rawCounter =
                        currentCounter,

                    previousCounter =
                        previousCounter,

                    movement =
                        movement,
                )
            }

            StepMovementDecision.ACCEPT -> {

                acceptSafeDelta(
                    rawDelta =
                        rawDelta,

                    rawCounter =
                        currentCounter,

                    previousCounter =
                        previousCounter,

                    movement =
                        movement,
                )
            }
        }
    }

    private fun rejectVehicleDelta(
        rawDelta: Int,
        rawCounter: Float,
        previousCounter: Float,
        movement: StepMovementContext,
    ) {

        val rejected =
            rawDelta +
                    pendingSteps

        clearPending()

        lastIgnoredDelta =
            rejected

        lastAcceptedDelta =
            0

        lastStatus =
            "Vehicle movement ignored"

        listener.onStatusChanged(
            lastStatus,
        )

        notifyDebug(
            rawCounter =
                rawCounter,

            previousCounter =
                previousCounter,

            delta =
                rawDelta,

            reason =
                "VEHICLE_REJECTED",

            movement =
                movement,
        )
    }

    private fun holdPendingDelta(
        rawDelta: Int,
        rawCounter: Float,
        previousCounter: Float,
        movement: StepMovementContext,
    ) {

        val now =
            SystemClock.elapsedRealtime()

        if (pendingSteps == 0) {

            pendingSinceElapsedMs =
                now

            pendingContainsVehicleRisk =
                movement.vehicleRisk

        } else {

            pendingContainsVehicleRisk =
                pendingContainsVehicleRisk ||
                        movement.vehicleRisk
        }

        val newPendingTotal =
            pendingSteps +
                    rawDelta

        if (
            newPendingTotal >
            MAX_PENDING_STEPS
        ) {

            lastIgnoredDelta =
                newPendingTotal

            lastAcceptedDelta =
                0

            clearPending()

            lastStatus =
                "Unverified movement ignored"

            listener.onStatusChanged(
                lastStatus,
            )

            notifyDebug(
                rawCounter =
                    rawCounter,

                previousCounter =
                    previousCounter,

                delta =
                    rawDelta,

                reason =
                    "PENDING_OVERFLOW_REJECTED",

                movement =
                    movement,
            )

            return
        }

        pendingSteps =
            newPendingTotal

        lastAcceptedDelta =
            0

        lastIgnoredDelta =
            0

        lastStatus =
            "Verifying movement"

        listener.onStatusChanged(
            lastStatus,
        )

        notifyDebug(
            rawCounter =
                rawCounter,

            previousCounter =
                previousCounter,

            delta =
                rawDelta,

            reason =
                "PENDING_VERIFICATION",

            movement =
                movement,
        )

        /*
         * Important:
         *
         * Pending steps must be re-evaluated even when the user
         * stops walking and therefore no new TYPE_STEP_COUNTER
         * event arrives.
         */
        schedulePendingResolution()
    }

    private fun schedulePendingResolution() {

        if (
            pendingResolutionJob
                ?.isActive == true
        ) {
            return
        }

        pendingResolutionJob =
            trackerScope.launch {

                while (started) {

                    delay(
                        PENDING_RECHECK_INTERVAL_MS,
                    )

                    val keepWaiting =
                        eventMutex.withLock {

                            resolvePendingWithoutSensorEvent()
                        }

                    if (!keepWaiting) {
                        break
                    }
                }

                pendingResolutionJob =
                    null
            }
    }


    private suspend fun resolvePendingWithoutSensorEvent():
            Boolean {

        if (
            !started ||
            pendingSteps <= 0
        ) {
            return false
        }

        val now =
            SystemClock.elapsedRealtime()

        val pendingAgeMs =
            if (
                pendingSinceElapsedMs > 0L
            ) {
                now -
                        pendingSinceElapsedMs
            } else {
                0L
            }

        val movement =
            movementContext()

        val vehicleEvidenceInsidePending =
            pendingSinceElapsedMs > 0L &&
                    movement
                        .lastVehicleEvidenceElapsedMs >
                    0L &&
                    movement
                        .lastVehicleEvidenceElapsedMs >=
                    pendingSinceElapsedMs

        /*
         * Confirmed car/bicycle:
         * throw away the whole pending batch.
         */
        if (
            movement.decision ==
            StepMovementDecision.REJECT
        ) {

            rejectPendingSteps(
                reason =
                    "PENDING_VEHICLE_REJECTED",

                movement =
                    movement,
            )

            return false
        }

        /*
         * Pending window overlapped vehicle evidence.
         *
         * Even if Activity Recognition later becomes ACCEPT,
         * don't reward this ambiguous batch.
         */
        if (
            movement.decision ==
            StepMovementDecision.ACCEPT &&
            (
                    pendingContainsVehicleRisk ||
                            vehicleEvidenceInsidePending
                    )
        ) {

            rejectPendingSteps(
                reason =
                    "PENDING_VEHICLE_RISK_REJECTED",

                movement =
                    movement,
            )

            return false
        }

        /*
         * Movement is now considered safe.
         *
         * We no longer require another hardware step event.
         */
        if (
            movement.decision ==
            StepMovementDecision.ACCEPT &&
            pendingAgeMs >=
            MIN_PENDING_VERIFICATION_MS
        ) {

            acceptPendingSteps(
                movement =
                    movement,
            )

            return false
        }

        /*
         * Never keep unverified steps forever.
         *
         * For anti-cheat purposes an unresolved batch is discarded
         * rather than guessed as walking.
         */
        if (
            pendingAgeMs >=
            MAX_PENDING_AGE_MS
        ) {

            rejectPendingSteps(
                reason =
                    "PENDING_TIMEOUT_REJECTED",

                movement =
                    movement,
            )

            return false
        }

        return true
    }


    private suspend fun acceptPendingSteps(
        movement: StepMovementContext,
    ) {

        val accepted =
            pendingSteps

        if (accepted <= 0) {
            clearPending(
                cancelResolutionJob =
                    false,
            )
            return
        }

        clearPending(
            cancelResolutionJob =
                false,
        )

        val updatedSteps =
            repository.addSteps(
                accepted,
            )

        lastAcceptedDelta =
            accepted

        lastIgnoredDelta =
            0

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
                lastRawCounter,

            previousCounter =
                lastRawCounter,

            delta =
                0,

            reason =
                "PENDING_ACCEPTED",

            movement =
                movement,
        )
    }


    private fun rejectPendingSteps(
        reason: String,
        movement: StepMovementContext,
    ) {

        val rejected =
            pendingSteps

        clearPending(
            cancelResolutionJob =
                false,
        )

        lastAcceptedDelta =
            0

        lastIgnoredDelta =
            rejected

        lastStatus =
            if (
                movement.vehicleRisk
            ) {
                "Vehicle movement ignored"
            } else {
                "Unverified movement ignored"
            }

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
                reason,

            movement =
                movement,
        )
    }

    private suspend fun acceptSafeDelta(
        rawDelta: Int,
        rawCounter: Float,
        previousCounter: Float,
        movement: StepMovementContext,
    ) {

        val now =
            SystemClock.elapsedRealtime()

        val hadPending =
            pendingSteps > 0

        val pendingAgeMs =
            if (
                hadPending &&
                pendingSinceElapsedMs > 0L
            ) {
                now -
                        pendingSinceElapsedMs
            } else {
                0L
            }

        val pendingExpired =
            hadPending &&
                    pendingAgeMs >
                    MAX_PENDING_AGE_MS

        val vehicleEvidenceInsidePending =
            hadPending &&
                    pendingSinceElapsedMs > 0L &&
                    movement
                        .lastVehicleEvidenceElapsedMs >
                    0L &&
                    movement
                        .lastVehicleEvidenceElapsedMs >=
                    pendingSinceElapsedMs

        /*
         * Pending deltas are credited only when they were held
         * for harmless warm-up / classification delay.
         *
         * Any pending interval touched by vehicle evidence is
         * discarded.
         */
        val discardPending =
            pendingContainsVehicleRisk ||
                    pendingExpired ||
                    vehicleEvidenceInsidePending

        val acceptedPending =
            if (discardPending) {
                0
            } else {
                pendingSteps
            }

        val ignoredPending =
            if (discardPending) {
                pendingSteps
            } else {
                0
            }

        clearPending()

        val acceptedDelta =
            rawDelta +
                    acceptedPending

        val updatedSteps =
            repository.addSteps(
                acceptedDelta,
            )

        lastAcceptedDelta =
            acceptedDelta

        lastIgnoredDelta =
            ignoredPending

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
                rawCounter,

            previousCounter =
                previousCounter,

            delta =
                rawDelta,

            reason =
                when {

                    ignoredPending > 0 -> {
                        "ACCEPTED_CURRENT_PENDING_REJECTED"
                    }

                    acceptedPending > 0 -> {
                        "ACCEPTED_WITH_PENDING"
                    }

                    else -> {
                        "ACCEPTED"
                    }
                },

            movement =
                movement,
        )
    }

    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int,
    ) = Unit

    private fun clearPending(
        cancelResolutionJob: Boolean = true,
    ) {

        if (cancelResolutionJob) {

            pendingResolutionJob
                ?.cancel()

            pendingResolutionJob =
                null
        }

        pendingSteps =
            0

        pendingSinceElapsedMs =
            0L

        pendingContainsVehicleRisk =
            false
    }

    private fun notifyDebug(
        rawCounter: Float?,
        previousCounter: Float?,
        delta: Int,
        reason: String,
        movement: StepMovementContext?,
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
                appendLine("Pending: $pendingSteps")
                appendLine("Reason: $reason")

                movement?.let {

                    appendLine(
                        "Movement: ${it.decision}",
                    )

                    appendLine(
                        "Movement reason: ${it.reason}",
                    )

                    appendLine(
                        it.debugSummary,
                    )
                }
            }

        listener.onDebugInfoChanged(
            debugText,
        )
    }

    companion object {

        /*
         * Existing large-jump guard.
         */
        private const val MAX_SAFE_DELTA =
            20_000

        /*
         * Pending quarantine is intentionally short.
         */
        private const val MAX_PENDING_AGE_MS =
            45_000L

        /*
         * Safety cap for unverified steps.
         */
        private const val MAX_PENDING_STEPS =
            250

        private const val PENDING_RECHECK_INTERVAL_MS =
            3_000L

        private const val MIN_PENDING_VERIFICATION_MS =
            12_000L


    }
}