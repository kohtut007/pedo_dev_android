package com.devzyden.pedodevandroid.data.step

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.devzyden.pedodevandroid.data.repository.StepRepository
import com.devzyden.pedodevandroid.util.debug.StepDiagnosticLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import java.time.LocalDate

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
    private var lastRecoveredUnvalidatedDelta =
        0

    private var firstReadingPending =
        true

    @Volatile
    private var settlingUntilElapsedMs =
        0L

    private var sensorCallbackCount =
        0L

    private var lastSensorLogElapsedMs =
        0L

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

        if (
            !StepRegisterSettling
                .shouldAttemptRegistration(
                    started,
                )
        ) {
            return registered
        }

        if (stepCounterSensor == null) {

            started =
                false

            registered =
                false

            logSensor(
                "sensorRegistered=false reason=unavailable",
            )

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

        firstReadingPending =
            true

        settlingUntilElapsedMs =
            SystemClock.elapsedRealtime() +
                    StepRegisterSettling
                        .POST_REGISTER_SETTLING_MS

        sensorCallbackCount =
            0L

        lastSensorLogElapsedMs =
            0L

        lastRecoveredUnvalidatedDelta =
            0

        started =
            true

        registered =
            sensorManager.registerListener(
                this,
                stepCounterSensor,
                SensorManager.SENSOR_DELAY_UI,
                0,
            )

        logSensor(
            "sensorRegistered=$registered " +
                    "sensorType=TYPE_STEP_COUNTER",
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

        logSensor(
            "sensorUnregistered=true sensorType=TYPE_STEP_COUNTER",
        )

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

        logSensorCallback(
            currentCounter,
        )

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

        val state =
            counterStateStore
                .getState()

        val previousCounter =
            state.lastCounterValue

        val currentDate =
            LocalDate
                .now()
                .toString()

        val observedAtEpochMs =
            System.currentTimeMillis()

        val observedElapsedRealtimeMs =
            SystemClock.elapsedRealtime()

        val isFirstReadingAfterStart =
            firstReadingPending

        firstReadingPending =
            false

        lastRawCounter =
            currentCounter

        val inSettlingWindow =
            StepRegisterSettling.isSettling(
                isFirstReading =
                    isFirstReadingAfterStart,
                nowElapsedMs =
                    observedElapsedRealtimeMs,
                settlingUntilElapsedMs =
                    settlingUntilElapsedMs,
            )

        val decision =
            StepRecoveryPolicy.evaluate(
                state = state,
                currentCounter = currentCounter,
                currentDate = currentDate,
                currentElapsedRealtimeMs =
                    observedElapsedRealtimeMs,
                maximumDelta =
                    if (inSettlingWindow) {
                        MAX_RECOVERABLE_DELTA
                    } else {
                        MAX_SAFE_DELTA
                    },
            )

        suspend fun recordObservation() {

            counterStateStore
                .recordObservation(
                    value = currentCounter,
                    date = currentDate,
                    observedAtEpochMs =
                        observedAtEpochMs,
                    observedElapsedRealtimeMs =
                        observedElapsedRealtimeMs,
                )
        }

        when (decision) {

            StepRecoveryDecision.BaselineRequired -> {

                recordObservation()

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

                if (isFirstReadingAfterStart) {
                    logRecovery(
                        previousCounter = null,
                        currentCounter = currentCounter,
                        rawDelta = 0,
                        storedToday =
                            repository.getTodaySteps(),
                        recoveredDelta = 0,
                        reason = "BASELINE_CREATED",
                        sameDay = false,
                        possibleSensorReset = false,
                    )
                }

                return
            }

            StepRecoveryDecision.SensorReset -> {

                recordObservation()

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

                if (isFirstReadingAfterStart) {
                    val storedToday =
                        repository.getTodaySteps()

                    logRecovery(
                        previousCounter = previousCounter,
                        currentCounter = currentCounter,
                        rawDelta = 0,
                        storedToday = storedToday,
                        recoveredDelta = 0,
                        reason = "COUNTER_RESET",
                        sameDay =
                            state.lastObservedDate ==
                                    currentDate,
                        possibleSensorReset = true,
                    )
                }

                return
            }

            StepRecoveryDecision.NoDelta -> {

                recordObservation()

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

                if (isFirstReadingAfterStart) {
                    val storedToday =
                        repository.getTodaySteps()

                    logRecovery(
                        previousCounter = previousCounter,
                        currentCounter = currentCounter,
                        rawDelta = 0,
                        storedToday = storedToday,
                        recoveredDelta = 0,
                        reason = "NO_DELTA",
                        sameDay =
                            state.lastObservedDate ==
                                    currentDate,
                        possibleSensorReset = false,
                    )
                }

                return
            }

            is StepRecoveryDecision.ExcessiveDelta -> {

                recordObservation()

                val ignored =
                    decision.rawDelta +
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

                val reason =
                    if (isFirstReadingAfterStart) {
                        "RECOVERY_DELTA_TOO_LARGE"
                    } else {
                        "LARGE_DELTA_IGNORED"
                    }

                notifyDebug(
                    rawCounter = currentCounter,
                    previousCounter = previousCounter,
                    delta = decision.rawDelta,
                    reason = reason,
                    movement = movementContext(),
                )

                if (isFirstReadingAfterStart) {
                    val storedToday =
                        repository.getTodaySteps()

                    logRecovery(
                        previousCounter = previousCounter,
                        currentCounter = currentCounter,
                        rawDelta = decision.rawDelta,
                        storedToday = storedToday,
                        recoveredDelta = 0,
                        reason = reason,
                        sameDay =
                            state.lastObservedDate ==
                                    currentDate,
                        possibleSensorReset = false,
                    )
                }

                return
            }

            is StepRecoveryDecision.CrossDayOrUnknown -> {

                recordObservation()

                clearPending()

                lastAcceptedDelta =
                    0

                lastIgnoredDelta =
                    decision.rawDelta

                lastStatus =
                    "Cross-day steps not attributed"

                listener.onStatusChanged(
                    lastStatus,
                )

                val reason =
                    if (state.lastObservedDate == null) {
                        "RECOVERY_DATE_UNKNOWN"
                    } else {
                        "RECOVERY_CROSS_DAY_UNATTRIBUTED"
                    }

                notifyDebug(
                    rawCounter = currentCounter,
                    previousCounter = previousCounter,
                    delta = decision.rawDelta,
                    reason = reason,
                    movement = movementContext(),
                )

                val storedToday =
                    repository.getTodaySteps()

                logRecovery(
                    previousCounter = previousCounter,
                    currentCounter = currentCounter,
                    rawDelta = decision.rawDelta,
                    storedToday = storedToday,
                    recoveredDelta = 0,
                    reason = reason,
                    sameDay = false,
                    possibleSensorReset = false,
                )

                return
            }

            is StepRecoveryDecision.SameDayDelta -> {

                val knownPreviousCounter =
                    previousCounter
                        ?: currentCounter

                /*
                 * First post-register reading and a short settling
                 * window only consume the cumulative hardware counter.
                 * They must never write Room or inflate the UI total.
                 */
                if (inSettlingWindow) {

                    recordObservation()

                    clearPending()

                    lastAcceptedDelta =
                        0

                    lastIgnoredDelta =
                        0

                    lastRecoveredUnvalidatedDelta =
                        0

                    lastStatus =
                        "Waiting for movement"

                    listener.onStatusChanged(
                        lastStatus,
                    )

                    val reason =
                        if (isFirstReadingAfterStart) {
                            "REGISTER_BASELINE_CONSUMED"
                        } else {
                            "REGISTER_SETTLING_CONSUMED"
                        }

                    notifyDebug(
                        rawCounter = currentCounter,
                        previousCounter = knownPreviousCounter,
                        delta = decision.rawDelta,
                        reason = reason,
                        movement = movementContext(),
                    )

                    logRecovery(
                        previousCounter = knownPreviousCounter,
                        currentCounter = currentCounter,
                        rawDelta = decision.rawDelta,
                        storedToday =
                            repository.getTodaySteps(),
                        recoveredDelta = 0,
                        reason = reason,
                        sameDay = true,
                        possibleSensorReset = false,
                    )

                    return
                }

                /*
                 * Always consume the hardware raw counter before
                 * ACCEPT / HOLD / REJECT so rejected movement cannot
                 * leak into a later walking delta.
                 */
                recordObservation()

                processValidatedRealtimeDelta(
                    rawDelta = decision.rawDelta,
                    currentCounter = currentCounter,
                    previousCounter = knownPreviousCounter,
                )
            }
        }
    }

    private suspend fun processValidatedRealtimeDelta(
        rawDelta: Int,
        currentCounter: Float,
        previousCounter: Float,
    ) {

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

    private fun logRecovery(
        previousCounter: Float?,
        currentCounter: Float,
        rawDelta: Int,
        storedToday: Int,
        recoveredDelta: Int,
        reason: String,
        sameDay: Boolean,
        possibleSensorReset: Boolean,
    ) {

        StepDiagnosticLog.d(
            context = appContext,
            tag = STEP_RECOVERY_TAG,
            message = "trackingEnabled=true " +
                    "previousRaw=${previousCounter ?: "-"} " +
                    "currentRaw=$currentCounter " +
                    "delta=$rawDelta " +
                    "storedToday=$storedToday " +
                    "recoveredDelta=$recoveredDelta " +
                    "acceptedAfterRecovery=$storedToday " +
                    "decision=$reason " +
                    "sameDay=$sameDay " +
                    "possibleSensorReset=$possibleSensorReset",
        )
    }

    private fun logSensorCallback(
        currentCounter: Float,
    ) {
        sensorCallbackCount +=
            1L

        val nowElapsedMs =
            SystemClock.elapsedRealtime()

        val callbackKind =
            if (sensorCallbackCount == 1L) {
                "first"
            } else {
                "subsequent"
            }

        val shouldLog =
            sensorCallbackCount <= 2L ||
                    nowElapsedMs - lastSensorLogElapsedMs >=
                    SENSOR_LOG_INTERVAL_MS

        if (!shouldLog) {
            return
        }

        lastSensorLogElapsedMs =
            nowElapsedMs

        logSensor(
            "callback=$callbackKind " +
                    "callbackCount=$sensorCallbackCount " +
                    "rawTypeStepCounter=$currentCounter " +
                    "registered=$registered",
        )
    }

    private fun logSensor(
        message: String,
    ) {
        StepDiagnosticLog.d(
            context = appContext,
            tag = STEP_SENSOR_TAG,
            message = message,
        )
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
            StepPendingPolicy.shouldDiscardPending(
                movementDecision =
                    movement.decision,
                pendingContainsVehicleRisk =
                    pendingContainsVehicleRisk,
                vehicleEvidenceInsidePending =
                    vehicleEvidenceInsidePending,
                pendingExpired =
                    false,
            )
        ) {

            rejectPendingSteps(
                reason =
                    if (
                        movement.decision ==
                        StepMovementDecision.REJECT
                    ) {
                        "PENDING_VEHICLE_REJECTED"
                    } else {
                        "PENDING_VEHICLE_RISK_REJECTED"
                    },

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
                appendLine(
                    "Recovered unvalidated delta: $lastRecoveredUnvalidatedDelta",
                )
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

        private const val STEP_SENSOR_TAG =
            "STEP_SENSOR"

        private const val STEP_RECOVERY_TAG =
            "STEP_RECOVERY"

        private const val SENSOR_LOG_INTERVAL_MS =
            30_000L

        /*
         * Recovery is an audit/display value only, never validated
         * progress. Keep the window intentionally bounded so a stale
         * or corrupt baseline cannot produce a surprising UI total.
         */
        private const val MAX_RECOVERABLE_DELTA =
            5_000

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
