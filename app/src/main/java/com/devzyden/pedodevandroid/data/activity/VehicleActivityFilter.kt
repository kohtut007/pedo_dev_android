package com.devzyden.pedodevandroid.data.activity

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.devzyden.pedodevandroid.data.step.StepMovementContext
import com.devzyden.pedodevandroid.data.step.StepMovementDecision
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

/**
 * Vehicle-only negative filter.
 *
 * TYPE_STEP_COUNTER remains the ONLY source of actual step counts.
 *
 * This class never creates steps.
 *
 * Strategy:
 *
 * 1. Activity Transition API
 *    - Primary / sticky source for IN_VEHICLE and ON_BICYCLE.
 *
 * 2. Activity Sampling API
 *    - Secondary evidence.
 *    - Detects vehicle movement when tracking starts inside a vehicle.
 *    - Provides pedestrian evidence for recovering stale transition state.
 *
 * 3. WALKING / ON_FOOT / RUNNING never generate steps.
 *
 * 4. VehicleActivityFilter can only:
 *    - ACCEPT
 *    - HOLD
 *    - REJECT
 *      hardware-generated step deltas.
 */
class VehicleActivityFilter(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    private val stateLock =
        Any()

    private var receiver: BroadcastReceiver? =
        null

    private var transitionPendingIntent: PendingIntent? =
        null

    private var samplingPendingIntent: PendingIntent? =
        null

    private var started =
        false

    private var recognitionAvailable =
        false

    private var startedAtElapsedMs =
        0L

    /*
     * Primary / authoritative Transition API state.
     */
    private var transitionVehicleActive =
        false

    private var transitionBicycleActive =
        false

    /*
     * Time when the current Activity Transition vehicle candidate
     * became active. Transition ENTER is not permanent proof of
     * vehicle movement by itself.
     */
    private var transitionCandidateStartedAtElapsedMs =
        0L

    private var consecutiveNonVehicleTransitionSamples =
        0

    private var lastNonVehicleTransitionSampleElapsedMs =
        0L

    /*
     * Secondary Sampling API vehicle state.
     */
    private var samplingVehicleBlocked =
        false

    private var consecutiveVehicleSamples =
        0

    private var consecutiveOnFootSamples =
        0

    private var lastVehicleCandidateAtElapsedMs =
        0L

    private var lastOnFootCandidateAtElapsedMs =
        0L

    /*
     * Historical vehicle evidence.
     *
     * This is intentionally not cleared by a normal vehicle EXIT.
     *
     * StepSensorTracker can use this timestamp to determine whether
     * a pending step batch overlapped vehicle evidence.
     */
    private var lastVehicleEvidenceElapsedMs =
        0L

    /*
     * Current unresolved vehicle evidence.
     *
     * Unlike lastVehicleEvidenceElapsedMs, this can be cleared when
     * the movement context becomes safe again.
     */
    private var unresolvedVehicleEvidenceElapsedMs =
        0L

    private var lastSamplingResultElapsedMs =
        0L

    /*
     * Recovery state for stale/stuck Transition IN_VEHICLE.
     *
     * A sustained sequence of strong pedestrian observations can
     * clear a stale transition state.
     */
    private var sustainedOnFootSinceElapsedMs =
        0L

    @Volatile
    var lastVehicleConfidence: Int =
        0
        private set

    @Volatile
    var lastOnFootConfidence: Int =
        0
        private set

    private var transitionRequestResolved =
        false

    private var transitionRequestActive =
        false

    private var samplingRequestResolved =
        false

    private var samplingRequestActive =
        false

    /**
     * Compatibility property for existing code.
     */
    val isVehicleMovement: Boolean
        get() =
            snapshot().decision ==
                    StepMovementDecision.REJECT

    fun start() {

        synchronized(stateLock) {

            if (started) {
                return
            }

            if (!hasGooglePlayServices()) {

                Log.w(
                    TAG,
                    "Google Play Services unavailable. Vehicle filtering disabled.",
                )

                resetRuntimeStateLocked()

                return
            }

            if (!hasActivityPermission()) {

                Log.w(
                    TAG,
                    "ACTIVITY_RECOGNITION permission missing. Vehicle filtering disabled.",
                )

                resetRuntimeStateLocked()

                return
            }

            resetRecognitionStateLocked()

            started =
                true

            recognitionAvailable =
                true

            startedAtElapsedMs =
                SystemClock.elapsedRealtime()
        }

        registerReceiver()

        requestTransitionUpdates()

        requestSamplingUpdates()
    }

    fun stop() {

        transitionPendingIntent?.let { callback ->

            try {

                ActivityRecognition
                    .getClient(appContext)
                    .removeActivityTransitionUpdates(
                        callback,
                    )

            } catch (
                securityException: SecurityException
            ) {

                Log.w(
                    TAG,
                    "Activity Recognition permission unavailable while removing transition updates.",
                    securityException,
                )

            } catch (
                exception: Exception
            ) {

                Log.w(
                    TAG,
                    "Unable to remove transition updates.",
                    exception,
                )
            }

            callback.cancel()
        }

        samplingPendingIntent?.let { callback ->

            try {

                ActivityRecognition
                    .getClient(appContext)
                    .removeActivityUpdates(
                        callback,
                    )

            } catch (
                securityException: SecurityException
            ) {

                Log.w(
                    TAG,
                    "Activity Recognition permission unavailable while removing sampling updates.",
                    securityException,
                )

            } catch (
                exception: Exception
            ) {

                Log.w(
                    TAG,
                    "Unable to remove sampling updates.",
                    exception,
                )
            }

            callback.cancel()
        }

        transitionPendingIntent =
            null

        samplingPendingIntent =
            null

        receiver?.let { registeredReceiver ->

            runCatching {

                appContext.unregisterReceiver(
                    registeredReceiver,
                )
            }
        }

        receiver =
            null

        synchronized(stateLock) {

            resetRuntimeStateLocked()
        }
    }

    /**
     * Snapshot consumed by StepSensorTracker.
     */
    fun snapshot(): StepMovementContext {

        synchronized(stateLock) {

            val now =
                SystemClock.elapsedRealtime()

            /*
             * Safety fallback:
             *
             * If a strong ON_FOOT sample has already accumulated
             * enough recovery evidence, evaluate it here too.
             *
             * Primary recovery also happens directly inside
             * processSamplingActivities().
             */
            updateTransitionRecoveryLocked(
                nowElapsedMs = now,
            )

            /*
             * Sampling-only vehicle block should not remain forever
             * if Activity Recognition stops delivering results.
             *
             * An active Transition vehicle state is handled separately.
             */
            if (
                samplingVehicleBlocked &&
                lastVehicleEvidenceElapsedMs > 0L &&
                now -
                lastVehicleEvidenceElapsedMs >
                SAMPLING_BLOCK_STALE_MS
            ) {

                Log.w(
                    TAG,
                    "Sampling-only vehicle block became stale; clearing provisional block.",
                )

                samplingVehicleBlocked =
                    false

                consecutiveVehicleSamples =
                    0

                consecutiveOnFootSamples =
                    0

                unresolvedVehicleEvidenceElapsedMs =
                    0L

                sustainedOnFootSinceElapsedMs =
                    0L
            }

            val evaluated =
                evaluateMovement(
                    started =
                        started,

                    recognitionAvailable =
                        recognitionAvailable,

                    transitionVehicleActive =
                        transitionVehicleActive,

                    transitionBicycleActive =
                        transitionBicycleActive,

                    samplingVehicleBlocked =
                        samplingVehicleBlocked,

                    unresolvedVehicleEvidenceElapsedMs =
                        unresolvedVehicleEvidenceElapsedMs,

                    lastSamplingResultElapsedMs =
                        lastSamplingResultElapsedMs,

                    lastOnFootConfidence =
                        lastOnFootConfidence,

                    lastVehicleConfidence =
                        lastVehicleConfidence,

                    startedAtElapsedMs =
                        startedAtElapsedMs,

                    nowElapsedMs =
                        now,

                    samplingRequestActive =
                        samplingRequestActive,
                )

            return StepMovementContext(
                decision =
                    evaluated.decision,

                reason =
                    evaluated.reason,

                vehicleRisk =
                    evaluated.vehicleRisk,

                lastVehicleEvidenceElapsedMs =
                    lastVehicleEvidenceElapsedMs,

                debugSummary =
                    buildDebugSummaryLocked(),
            )
        }
    }

    /**
     * Attempts to recover a stale Transition vehicle state.
     *
     * IMPORTANT:
     * This function does not create steps.
     *
     * It only changes movement classification from vehicle-blocked
     * back to normal movement after sufficiently strong pedestrian
     * evidence.
     */
    private fun updateTransitionRecoveryLocked(
        nowElapsedMs: Long,
    ) {

        /*
         * Nothing to recover when there is no active vehicle/bicycle
         * transition.
         */
        if (
            !transitionVehicleActive &&
            !transitionBicycleActive
        ) {

            sustainedOnFootSinceElapsedMs =
                0L

            return
        }

        /*
         * Only strong pedestrian evidence can recover from a sticky
         * vehicle transition.
         */
        if (
            lastOnFootConfidence <
            STRONG_ON_FOOT_CONFIDENCE
        ) {
            return
        }

        val lastOnFootSampleElapsedMs =
            lastOnFootCandidateAtElapsedMs

        if (
            lastOnFootSampleElapsedMs <= 0L
        ) {
            return
        }

        /*
         * Do not treat very old pedestrian evidence as continuous walking.
         */
        val continuityGapMs =
            nowElapsedMs -
                    lastOnFootSampleElapsedMs

        if (
            continuityGapMs >
            ON_FOOT_CONTINUITY_GAP_MS
        ) {

            sustainedOnFootSinceElapsedMs =
                lastOnFootSampleElapsedMs

            consecutiveOnFootSamples =
                1

            Log.d(
                TAG,
                "Pedestrian recovery continuity restarted. " +
                        "gapMs=$continuityGapMs",
            )

            return
        }

        /*
         * Start the sustained pedestrian interval when the first
         * valid ON_FOOT sample arrives.
         */
        if (
            sustainedOnFootSinceElapsedMs <= 0L
        ) {

            sustainedOnFootSinceElapsedMs =
                lastOnFootSampleElapsedMs
        }

        val sustainedOnFootDurationMs =
            nowElapsedMs -
                    sustainedOnFootSinceElapsedMs

        val vehicleEvidenceAgeMs =
            if (
                lastVehicleEvidenceElapsedMs > 0L
            ) {
                nowElapsedMs -
                        lastVehicleEvidenceElapsedMs
            } else {
                Long.MAX_VALUE
            }

        /*
         * Recent vehicle evidence still wins for a short safety window.
         *
         * This prevents one early ON_FOOT classification from
         * immediately cancelling a genuine IN_VEHICLE transition.
         */
        if (
            vehicleEvidenceAgeMs <
            MIN_TIME_AFTER_VEHICLE_EVIDENCE_MS
        ) {

            Log.d(
                TAG,
                "Transition recovery waiting for vehicle evidence age. " +
                        "vehicleAgeMs=$vehicleEvidenceAgeMs " +
                        "requiredMs=$MIN_TIME_AFTER_VEHICLE_EVIDENCE_MS",
            )

            return
        }

        /*
         * Require multiple strong pedestrian observations.
         */
        if (
            consecutiveOnFootSamples <
            REQUIRED_ON_FOOT_SAMPLES_FOR_RECOVERY
        ) {

            Log.d(
                TAG,
                "Transition recovery waiting for pedestrian samples. " +
                        "samples=$consecutiveOnFootSamples " +
                        "required=$REQUIRED_ON_FOOT_SAMPLES_FOR_RECOVERY",
            )

            return
        }

        /*
         * Require a short but real sustained walking period.
         *
         * This is deliberately 20 seconds instead of 90 seconds.
         */
        if (
            sustainedOnFootDurationMs <
            SUSTAINED_ON_FOOT_DURATION_MS
        ) {

            Log.d(
                TAG,
                "Transition recovery pending pedestrian duration. " +
                        "samples=$consecutiveOnFootSamples " +
                        "durationMs=$sustainedOnFootDurationMs " +
                        "requiredMs=$SUSTAINED_ON_FOOT_DURATION_MS " +
                        "vehicleAgeMs=$vehicleEvidenceAgeMs",
            )

            return
        }

        /*
         * Genuine walking has now been sufficiently established.
         *
         * Release both the transition and sampling vehicle blocks.
         */
        Log.i(
            TAG,
            "Transition vehicle block CLEARED by pedestrian evidence. " +
                    "samples=$consecutiveOnFootSamples " +
                    "durationMs=$sustainedOnFootDurationMs " +
                    "vehicleAgeMs=$vehicleEvidenceAgeMs",
        )

        transitionVehicleActive =
            false

        transitionBicycleActive =
            false

        sustainedOnFootSinceElapsedMs =
            0L

        samplingVehicleBlocked =
            false

        consecutiveVehicleSamples =
            0

        consecutiveOnFootSamples =
            0

        lastVehicleCandidateAtElapsedMs =
            0L

        unresolvedVehicleEvidenceElapsedMs =
            0L

        /*
         * IMPORTANT:
         *
         * Keep lastVehicleEvidenceElapsedMs as historical evidence.
         * StepSensorTracker uses it to protect pending deltas that
         * overlapped vehicle movement.
         */
    }

    private fun registerReceiver() {

        if (receiver != null) {
            return
        }

        val activityReceiver =
            object : BroadcastReceiver() {

                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {

                    when (intent.action) {

                        ACTION_TRANSITION_UPDATE -> {

                            processTransitionIntent(
                                intent,
                            )
                        }

                        ACTION_SAMPLING_UPDATE -> {

                            processSamplingIntent(
                                intent,
                            )
                        }
                    }
                }
            }

        val filter =
            IntentFilter().apply {

                addAction(
                    ACTION_TRANSITION_UPDATE,
                )

                addAction(
                    ACTION_SAMPLING_UPDATE,
                )
            }

        ContextCompat.registerReceiver(
            appContext,
            activityReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        receiver =
            activityReceiver
    }

    @SuppressLint("MissingPermission")
    private fun requestTransitionUpdates() {

        val callback =
            createPendingIntent(
                action =
                    ACTION_TRANSITION_UPDATE,

                requestCode =
                    REQUEST_TRANSITION,
            )

        transitionPendingIntent =
            callback

        val request =
            ActivityTransitionRequest(
                listOf(
                    transition(
                        DetectedActivity.IN_VEHICLE,
                        ActivityTransition.ACTIVITY_TRANSITION_ENTER,
                    ),
                    transition(
                        DetectedActivity.IN_VEHICLE,
                        ActivityTransition.ACTIVITY_TRANSITION_EXIT,
                    ),
                    transition(
                        DetectedActivity.ON_BICYCLE,
                        ActivityTransition.ACTIVITY_TRANSITION_ENTER,
                    ),
                    transition(
                        DetectedActivity.ON_BICYCLE,
                        ActivityTransition.ACTIVITY_TRANSITION_EXIT,
                    ),
                ),
            )

        ActivityRecognition
            .getClient(appContext)
            .requestActivityTransitionUpdates(
                request,
                callback,
            )
            .addOnSuccessListener {

                synchronized(stateLock) {

                    transitionRequestResolved =
                        true

                    transitionRequestActive =
                        true

                    updateRecognitionAvailabilityLocked()
                }

                Log.i(
                    TAG,
                    "Activity Transition vehicle filter active.",
                )
            }
            .addOnFailureListener { error ->

                synchronized(stateLock) {

                    transitionRequestResolved =
                        true

                    transitionRequestActive =
                        false

                    updateRecognitionAvailabilityLocked()
                }

                Log.w(
                    TAG,
                    "Activity Transition registration failed.",
                    error,
                )
            }
    }

    @SuppressLint("MissingPermission")
    private fun requestSamplingUpdates() {

        val callback =
            createPendingIntent(
                action =
                    ACTION_SAMPLING_UPDATE,

                requestCode =
                    REQUEST_SAMPLING,
            )

        samplingPendingIntent =
            callback

        ActivityRecognition
            .getClient(appContext)
            .requestActivityUpdates(
                SAMPLING_INTERVAL_MS,
                callback,
            )
            .addOnSuccessListener {

                synchronized(stateLock) {

                    samplingRequestResolved =
                        true

                    samplingRequestActive =
                        true

                    updateRecognitionAvailabilityLocked()
                }

                Log.i(
                    TAG,
                    "Activity Sampling vehicle filter active.",
                )
            }
            .addOnFailureListener { error ->

                synchronized(stateLock) {

                    samplingRequestResolved =
                        true

                    samplingRequestActive =
                        false

                    updateRecognitionAvailabilityLocked()
                }

                Log.w(
                    TAG,
                    "Activity Sampling registration failed.",
                    error,
                )
            }
    }

    private fun processTransitionIntent(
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

        result.transitionEvents
            .forEach { event ->

                val now =
                    SystemClock.elapsedRealtime()

                synchronized(stateLock) {

                    when (event.activityType) {

                        DetectedActivity.IN_VEHICLE -> {

                            when (event.transitionType) {

                                ActivityTransition
                                    .ACTIVITY_TRANSITION_ENTER -> {

                                    transitionVehicleActive =
                                        true

                                    transitionCandidateStartedAtElapsedMs =
                                        now

                                    consecutiveNonVehicleTransitionSamples =
                                        0

                                    lastNonVehicleTransitionSampleElapsedMs =
                                        0L

                                    sustainedOnFootSinceElapsedMs =
                                        0L

                                    consecutiveOnFootSamples =
                                        0

                                    lastOnFootCandidateAtElapsedMs =
                                        0L

                                    Log.i(
                                        TAG,
                                        "TRANSITION ENTER: IN_VEHICLE",
                                    )
                                }

                                ActivityTransition
                                    .ACTIVITY_TRANSITION_EXIT -> {

                                    transitionVehicleActive =
                                        false

                                    transitionCandidateStartedAtElapsedMs =
                                        0L

                                    consecutiveNonVehicleTransitionSamples =
                                        0

                                    lastNonVehicleTransitionSampleElapsedMs =
                                        0L

                                    sustainedOnFootSinceElapsedMs =
                                        0L

                                    Log.i(
                                        TAG,
                                        "TRANSITION EXIT: IN_VEHICLE",
                                    )

                                    handleAuthoritativeVehicleExitLocked()
                                }
                            }
                        }

                        DetectedActivity.ON_BICYCLE -> {

                            when (event.transitionType) {

                                ActivityTransition
                                    .ACTIVITY_TRANSITION_ENTER -> {

                                    transitionBicycleActive =
                                        true

                                    transitionCandidateStartedAtElapsedMs =
                                        now

                                    consecutiveNonVehicleTransitionSamples =
                                        0

                                    lastNonVehicleTransitionSampleElapsedMs =
                                        0L

                                    sustainedOnFootSinceElapsedMs =
                                        0L

                                    consecutiveOnFootSamples =
                                        0

                                    lastOnFootCandidateAtElapsedMs =
                                        0L

                                    Log.i(
                                        TAG,
                                        "TRANSITION ENTER: ON_BICYCLE",
                                    )
                                }

                                ActivityTransition
                                    .ACTIVITY_TRANSITION_EXIT -> {

                                    transitionBicycleActive =
                                        false

                                    transitionCandidateStartedAtElapsedMs =
                                        0L

                                    consecutiveNonVehicleTransitionSamples =
                                        0

                                    lastNonVehicleTransitionSampleElapsedMs =
                                        0L

                                    Log.i(
                                        TAG,
                                        "TRANSITION EXIT: ON_BICYCLE",
                                    )

                                    handleAuthoritativeVehicleExitLocked()
                                }
                            }
                        }
                    }
                }
            }
    }

    private fun processSamplingIntent(
        intent: Intent,
    ) {

        if (
            !ActivityRecognitionResult
                .hasResult(intent)
        ) {
            return
        }

        val result =
            ActivityRecognitionResult
                .extractResult(intent)
                ?: return

        processSamplingActivities(
            result.probableActivities,
        )
    }

    private fun processSamplingActivities(
        activities: List<DetectedActivity>,
    ) {

        val vehicleConfidence =
            activities
                .filter {
                    it.type ==
                            DetectedActivity.IN_VEHICLE ||
                            it.type ==
                            DetectedActivity.ON_BICYCLE
                }
                .maxOfOrNull {
                    it.confidence
                }
                ?: 0

        val onFootConfidence =
            activities
                .filter {
                    it.type ==
                            DetectedActivity.ON_FOOT ||
                            it.type ==
                            DetectedActivity.WALKING ||
                            it.type ==
                            DetectedActivity.RUNNING
                }
                .maxOfOrNull {
                    it.confidence
                }
                ?: 0

        lastVehicleConfidence =
            vehicleConfidence

        lastOnFootConfidence =
            onFootConfidence

        val now =
            SystemClock.elapsedRealtime()

        synchronized(stateLock) {

            lastSamplingResultElapsedMs =
                now

            Log.d(
                TAG,
                "sample vehicle=$vehicleConfidence " +
                        "onFoot=$onFootConfidence " +
                        "transitionVehicle=$transitionVehicleActive " +
                        "transitionBike=$transitionBicycleActive " +
                        "samplingBlocked=$samplingVehicleBlocked",
            )

            /*
             * Vehicle evidence always has priority.
             */
            if (
                vehicleConfidence >=
                HIGH_VEHICLE_CONFIDENCE
            ) {

                markVehicleEvidenceLocked(
                    now,
                )

                samplingVehicleBlocked =
                    true

                consecutiveVehicleSamples =
                    REQUIRED_VEHICLE_SAMPLES

                consecutiveNonVehicleTransitionSamples =
                    0

                lastNonVehicleTransitionSampleElapsedMs =
                    0L

                consecutiveOnFootSamples =
                    0

                sustainedOnFootSinceElapsedMs =
                    0L

                lastOnFootCandidateAtElapsedMs =
                    0L

                Log.i(
                    TAG,
                    "Sampling vehicle BLOCKED immediately. confidence=$vehicleConfidence",
                )

                return
            }

            if (
                vehicleConfidence >=
                MODERATE_VEHICLE_CONFIDENCE
            ) {

                markVehicleEvidenceLocked(
                    now,
                )

                if (
                    lastVehicleCandidateAtElapsedMs == 0L ||
                    now -
                    lastVehicleCandidateAtElapsedMs >
                    VEHICLE_SAMPLE_WINDOW_MS
                ) {

                    consecutiveVehicleSamples =
                        1

                } else {

                    consecutiveVehicleSamples +=
                        1
                }

                lastVehicleCandidateAtElapsedMs =
                    now
                consecutiveNonVehicleTransitionSamples =
                    0

                lastNonVehicleTransitionSampleElapsedMs =
                    0L

                consecutiveOnFootSamples =
                    0

                sustainedOnFootSinceElapsedMs =
                    0L

                lastOnFootCandidateAtElapsedMs =
                    0L

                if (
                    consecutiveVehicleSamples >=
                    REQUIRED_VEHICLE_SAMPLES
                ) {

                    samplingVehicleBlocked =
                        true

                    Log.i(
                        TAG,
                        "Sampling vehicle BLOCKED after confirmation. confidence=$vehicleConfidence",
                    )
                }

                return
            }

            /*
             * Stale Transition candidate recovery.
             *
             * A Transition ENTER remains HOLD until fresh Sampling
             * corroborates vehicle movement. Repeated fresh samples
             * with low vehicle confidence and at least some pedestrian
             * evidence can release a stale transition.
             *
             * This never creates steps.
             */
            if (
                (transitionVehicleActive ||
                        transitionBicycleActive) &&
                vehicleConfidence <
                MODERATE_VEHICLE_CONFIDENCE &&
                onFootConfidence > 0
            ) {

                val previousNonVehicleSampleElapsedMs =
                    lastNonVehicleTransitionSampleElapsedMs

                val nonVehicleContinuityValid =
                    previousNonVehicleSampleElapsedMs > 0L &&
                            now -
                            previousNonVehicleSampleElapsedMs <=
                            VEHICLE_SAMPLE_WINDOW_MS

                if (
                    nonVehicleContinuityValid
                ) {
                    consecutiveNonVehicleTransitionSamples +=
                        1
                } else {
                    consecutiveNonVehicleTransitionSamples =
                        1
                }

                lastNonVehicleTransitionSampleElapsedMs =
                    now

                if (
                    consecutiveNonVehicleTransitionSamples >=
                    REQUIRED_NON_VEHICLE_TRANSITION_SAMPLES
                ) {

                    val candidateAgeMs =
                        if (
                            transitionCandidateStartedAtElapsedMs > 0L
                        ) {
                            now -
                                    transitionCandidateStartedAtElapsedMs
                        } else {
                            0L
                        }

                    Log.i(
                        TAG,
                        "Stale transition candidate cleared. " +
                                "samples=$consecutiveNonVehicleTransitionSamples " +
                                "ageMs=$candidateAgeMs " +
                                "vehicleConf=$vehicleConfidence " +
                                "onFootConf=$onFootConfidence",
                    )

                    transitionVehicleActive =
                        false

                    transitionBicycleActive =
                        false

                    transitionCandidateStartedAtElapsedMs =
                        0L

                    consecutiveNonVehicleTransitionSamples =
                        0

                    lastNonVehicleTransitionSampleElapsedMs =
                        0L

                    sustainedOnFootSinceElapsedMs =
                        0L

                    consecutiveOnFootSamples =
                        0

                    lastOnFootCandidateAtElapsedMs =
                        0L

                    lastVehicleCandidateAtElapsedMs =
                        0L

                    unresolvedVehicleEvidenceElapsedMs =
                        0L
                }

                if (
                    transitionVehicleActive ||
                    transitionBicycleActive
                ) {
                    return
                }
            }

            /*
             * Strong pedestrian evidence.
             *
             * This NEVER creates steps.
             */
            if (
                onFootConfidence >=
                STRONG_ON_FOOT_CONFIDENCE
            ) {

                val previousOnFootSampleElapsedMs =
                    lastOnFootCandidateAtElapsedMs

                /*
                 * IMPORTANT:
                 * Calculate continuity BEFORE overwriting the previous
                 * sample timestamp.
                 */
                val onFootContinuityValid =
                    previousOnFootSampleElapsedMs > 0L &&
                            now -
                            previousOnFootSampleElapsedMs <=
                            ON_FOOT_CONTINUITY_GAP_MS

                if (
                    onFootContinuityValid
                ) {

                    consecutiveOnFootSamples +=
                        1

                } else {

                    consecutiveOnFootSamples =
                        1

                    sustainedOnFootSinceElapsedMs =
                        if (
                            transitionVehicleActive ||
                            transitionBicycleActive
                        ) {
                            now
                        } else {
                            0L
                        }
                }

                lastOnFootCandidateAtElapsedMs =
                    now

                consecutiveVehicleSamples =
                    0

                /*
                 * When a Transition vehicle state is active, begin
                 * / continue recovery evaluation immediately here.
                 *
                 * We intentionally do NOT bypass the vehicle block
                 * after only one ON_FOOT result.
                 */
                if (
                    transitionVehicleActive ||
                    transitionBicycleActive
                ) {

                    updateTransitionRecoveryLocked(
                        nowElapsedMs = now,
                    )

                    Log.d(
                        TAG,
                        "Pedestrian recovery evidence. " +
                                "samples=$consecutiveOnFootSamples " +
                                "since=$sustainedOnFootSinceElapsedMs " +
                                "vehicleActive=${transitionVehicleActive || transitionBicycleActive}",
                    )

                    return
                }

                /*
                 * Sampling-only vehicle state can be cleared after
                 * repeated strong pedestrian evidence and sufficient
                 * time since the last vehicle evidence.
                 */
                val vehicleEvidenceAgeMs =
                    if (
                        lastVehicleEvidenceElapsedMs > 0L
                    ) {
                        now -
                                lastVehicleEvidenceElapsedMs
                    } else {
                        Long.MAX_VALUE
                    }

                if (
                    consecutiveOnFootSamples >=
                    REQUIRED_ON_FOOT_SAMPLES &&
                    vehicleEvidenceAgeMs >=
                    MIN_TIME_AFTER_VEHICLE_EVIDENCE_MS
                ) {

                    if (
                        samplingVehicleBlocked
                    ) {

                        Log.i(
                            TAG,
                            "Sampling vehicle block CLEARED by confirmed pedestrian activity.",
                        )
                    }

                    samplingVehicleBlocked =
                        false

                    unresolvedVehicleEvidenceElapsedMs =
                        0L

                    lastVehicleCandidateAtElapsedMs =
                        0L
                }

                return
            }

            /*
             * STILL / UNKNOWN / TILTING do not clear vehicle state.
             *
             * This is important for stop-and-go traffic.
             */
        }
    }

    private fun handleAuthoritativeVehicleExitLocked() {

        if (
            transitionVehicleActive ||
            transitionBicycleActive
        ) {
            return
        }

        /*
         * Transition EXIT is authoritative.
         *
         * Genuine walking can resume immediately.
         */
        samplingVehicleBlocked =
            false

        consecutiveVehicleSamples =
            0

        consecutiveOnFootSamples =
            0

        lastVehicleCandidateAtElapsedMs =
            0L

        lastOnFootCandidateAtElapsedMs =
            0L

        unresolvedVehicleEvidenceElapsedMs =
            0L

        sustainedOnFootSinceElapsedMs =
            0L
    }

    private fun markVehicleEvidenceLocked(
        nowElapsedMs: Long,
    ) {

        /*
         * Historical evidence used for pending-step protection.
         */
        lastVehicleEvidenceElapsedMs =
            nowElapsedMs

        /*
         * Current unresolved evidence used by movement evaluation.
         */
        unresolvedVehicleEvidenceElapsedMs =
            nowElapsedMs
    }

    private fun transition(
        activityType: Int,
        transitionType: Int,
    ): ActivityTransition {

        return ActivityTransition
            .Builder()
            .setActivityType(
                activityType,
            )
            .setActivityTransition(
                transitionType,
            )
            .build()
    }

    private fun createPendingIntent(
        action: String,
        requestCode: Int,
    ): PendingIntent {

        val intent =
            Intent(
                action,
            ).apply {

                setPackage(
                    appContext.packageName,
                )
            }

        val flags =
            PendingIntent.FLAG_UPDATE_CURRENT or
                    if (
                        Build.VERSION.SDK_INT >=
                        Build.VERSION_CODES.S
                    ) {
                        PendingIntent.FLAG_MUTABLE
                    } else {
                        0
                    }

        return PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            flags,
        )
    }

    private fun updateRecognitionAvailabilityLocked() {

        recognitionAvailable =
            transitionRequestActive ||
                    samplingRequestActive ||
                    !transitionRequestResolved ||
                    !samplingRequestResolved
    }

    private fun buildDebugSummaryLocked(): String {

        val now =
            SystemClock.elapsedRealtime()

        val vehicleEvidenceAgeMs =
            if (
                lastVehicleEvidenceElapsedMs > 0L
            ) {
                now -
                        lastVehicleEvidenceElapsedMs
            } else {
                -1L
            }

        val pedestrianDurationMs =
            if (
                sustainedOnFootSinceElapsedMs > 0L
            ) {
                now -
                        sustainedOnFootSinceElapsedMs
            } else {
                0L
            }

        return buildString {

            append(
                "AR available=$recognitionAvailable",
            )

            append(
                " transitionCar=$transitionVehicleActive",
            )

            append(
                " transitionBike=$transitionBicycleActive",
            )

            append(
                " sampleBlock=$samplingVehicleBlocked",
            )

            append(
                " vehicleConf=$lastVehicleConfidence",
            )

            append(
                " onFootConf=$lastOnFootConfidence",
            )

            append(
                " onFootSamples=$consecutiveOnFootSamples",
            )

            append(
                " pedestrianDurationMs=$pedestrianDurationMs",
            )

            append(
                " vehicleEvidenceAgeMs=$vehicleEvidenceAgeMs",
            )

            append(
                " lastSamplingResult=$lastSamplingResultElapsedMs",
            )
        }
    }

    private fun resetRecognitionStateLocked() {

        transitionVehicleActive =
            false

        transitionBicycleActive =
            false

        transitionCandidateStartedAtElapsedMs =
            0L

        consecutiveNonVehicleTransitionSamples =
            0

        lastNonVehicleTransitionSampleElapsedMs =
            0L

        samplingVehicleBlocked =
            false

        consecutiveVehicleSamples =
            0

        consecutiveOnFootSamples =
            0

        lastVehicleCandidateAtElapsedMs =
            0L

        lastOnFootCandidateAtElapsedMs =
            0L

        lastVehicleEvidenceElapsedMs =
            0L

        unresolvedVehicleEvidenceElapsedMs =
            0L

        lastSamplingResultElapsedMs =
            0L

        lastVehicleConfidence =
            0

        lastOnFootConfidence =
            0

        sustainedOnFootSinceElapsedMs =
            0L

        transitionRequestResolved =
            false

        transitionRequestActive =
            false

        samplingRequestResolved =
            false

        samplingRequestActive =
            false
    }

    private fun resetRuntimeStateLocked() {

        resetRecognitionStateLocked()

        started =
            false

        recognitionAvailable =
            false

        startedAtElapsedMs =
            0L
    }

    private fun hasActivityPermission():
            Boolean {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.Q
        ) {
            return true
        }

        return ContextCompat
            .checkSelfPermission(
                appContext,
                Manifest.permission.ACTIVITY_RECOGNITION,
            ) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun hasGooglePlayServices():
            Boolean {

        return GoogleApiAvailability
            .getInstance()
            .isGooglePlayServicesAvailable(
                appContext,
            ) ==
                ConnectionResult.SUCCESS
    }

    companion object {

        private const val TAG =
            "PedoVehicleFilter"

        private const val ACTION_TRANSITION_UPDATE =
            "com.devzyden.pedodevandroid.activity.TRANSITION_UPDATE"

        private const val ACTION_SAMPLING_UPDATE =
            "com.devzyden.pedodevandroid.activity.SAMPLING_UPDATE"

        private const val REQUEST_TRANSITION =
            4401

        private const val REQUEST_SAMPLING =
            4402

        /*
         * Activity Sampling API interval.
         */
        private const val SAMPLING_INTERVAL_MS =
            10_000L

        /*
         * Strong vehicle evidence.
         */
        private const val HIGH_VEHICLE_CONFIDENCE =
            75

        /*
         * Moderate vehicle evidence.
         */
        private const val MODERATE_VEHICLE_CONFIDENCE =
            55

        /*
         * Strong pedestrian evidence.
         */
        private const val STRONG_ON_FOOT_CONFIDENCE =
            70

        /*
         * Sampling vehicle confirmation.
         */
        private const val REQUIRED_VEHICLE_SAMPLES =
            2

        /*
         * Fresh non-vehicle Sampling results required to clear a
         * stale Transition ENTER candidate.
         */
        private const val REQUIRED_NON_VEHICLE_TRANSITION_SAMPLES =
            3

        /*
         * Sampling-only vehicle block can clear after two strong
         * pedestrian observations.
         */
        private const val REQUIRED_ON_FOOT_SAMPLES =
            2

        /*
         * Stale Transition recovery is intentionally stricter than
         * sampling-only recovery.
         *
         * Four strong pedestrian samples at ~10-second sampling
         * intervals produce approximately 30 seconds of sustained
         * evidence.
         */
        private const val REQUIRED_ON_FOOT_SAMPLES_FOR_RECOVERY =
            2

        private const val VEHICLE_SAMPLE_WINDOW_MS =
            25_000L

        private const val ON_FOOT_SAMPLE_WINDOW_MS =
            30_000L

        private const val INITIAL_CLASSIFICATION_WARMUP_MS =
            15_000L

        private const val UNCERTAIN_VEHICLE_HOLD_MS =
            20_000L

        /*
          * Once strong pedestrian evidence is observed,
          * do not keep the user blocked for a full minute.
          *
          * Vehicle evidence must still be recent enough to matter,
          * but genuine walking should recover quickly.
          */
        private const val MIN_TIME_AFTER_VEHICLE_EVIDENCE_MS =
            20_000L

        /*
         * Maximum allowed gap between strong pedestrian observations.
         */
        private const val ON_FOOT_CONTINUITY_GAP_MS =
            30_000L

        /*
         * Two strong ON_FOOT samples are normally ~10 seconds apart.
         *
         * Twenty seconds gives a short safety window while avoiding
         * the 60-90 second false-negative behaviour seen in testing.
         */
        private const val SUSTAINED_ON_FOOT_DURATION_MS =
            90_000L

        private const val SAMPLING_RESULT_FRESH_MS =
            25_000L

        /*
         * Safety valve only for Sampling API.
         *
         * Transition vehicle recovery is handled separately.
         */
        private const val SAMPLING_BLOCK_STALE_MS =
            180_000L

        /**
         * Pure movement decision used by snapshot() and unit tests.
         *
         * Does not credit steps.
         *
         * TYPE_STEP_COUNTER remains the only production step source.
         */
        internal fun evaluateMovement(
            started: Boolean,
            recognitionAvailable: Boolean,
            transitionVehicleActive: Boolean,
            transitionBicycleActive: Boolean,
            samplingVehicleBlocked: Boolean,
            unresolvedVehicleEvidenceElapsedMs: Long,
            lastSamplingResultElapsedMs: Long,
            lastOnFootConfidence: Int,
            lastVehicleConfidence: Int,
            startedAtElapsedMs: Long,
            nowElapsedMs: Long,
            samplingRequestActive: Boolean,
        ): VehicleMovementEvaluation {

            /*
             * If Activity Recognition is unavailable, this filter
             * cannot prove vehicle movement.
             *
             * Therefore do not manufacture a vehicle block here.
             *
             * TYPE_STEP_COUNTER remains the step source.
             */
            if (
                !started ||
                !recognitionAvailable
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.ACCEPT,

                    reason =
                        "ACTIVITY_RECOGNITION_UNAVAILABLE",

                    vehicleRisk =
                        false,
                )
            }

            /*
             * Primary Transition vehicle state.
             */
            if (
                transitionVehicleActive
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.HOLD,

                    reason =
                        "TRANSITION_IN_VEHICLE",

                    vehicleRisk =
                        false,
                )
            }

            /*
             * Primary Transition bicycle state.
             */
            if (
                transitionBicycleActive
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.HOLD,

                    reason =
                        "TRANSITION_ON_BICYCLE",

                    vehicleRisk =
                        false,
                )
            }

            /*
             * Secondary Sampling vehicle state.
             */
            if (
                samplingVehicleBlocked
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.REJECT,

                    reason =
                        "SAMPLING_VEHICLE_CONFIRMED",

                    vehicleRisk =
                        true,
                )
            }

            /*
             * Recent unresolved vehicle evidence gets a short HOLD.
             */
            val unresolvedVehicleRisk =
                unresolvedVehicleEvidenceElapsedMs > 0L &&
                        nowElapsedMs -
                        unresolvedVehicleEvidenceElapsedMs <=
                        UNCERTAIN_VEHICLE_HOLD_MS

            if (
                unresolvedVehicleRisk
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.HOLD,

                    reason =
                        "VEHICLE_EVIDENCE_PENDING",

                    vehicleRisk =
                        true,
                )
            }

            val samplingFresh =
                lastSamplingResultElapsedMs > 0L &&
                        nowElapsedMs -
                        lastSamplingResultElapsedMs <=
                        SAMPLING_RESULT_FRESH_MS

            val strongPedestrian =
                samplingFresh &&
                        lastOnFootConfidence >=
                        STRONG_ON_FOOT_CONFIDENCE &&
                        lastVehicleConfidence <
                        MODERATE_VEHICLE_CONFIDENCE

            /*
             * Initial warmup.
             */
            val stillWarmingUp =
                nowElapsedMs -
                        startedAtElapsedMs <
                        INITIAL_CLASSIFICATION_WARMUP_MS

            if (
                stillWarmingUp &&
                !strongPedestrian
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.HOLD,

                    reason =
                        "ACTIVITY_RECOGNITION_WARMUP",

                    vehicleRisk =
                        false,
                )
            }

            /*
             * Tracking can start while already inside a vehicle.
             *
             * Wait for the first sampling result before trusting the
             * initial hardware delta.
             */
            val awaitingFirstSample =
                samplingRequestActive &&
                        lastSamplingResultElapsedMs == 0L &&
                        nowElapsedMs -
                        startedAtElapsedMs <
                        INITIAL_CLASSIFICATION_WARMUP_MS +
                        SAMPLING_RESULT_FRESH_MS

            if (
                awaitingFirstSample
            ) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.HOLD,

                    reason =
                        "NO_VEHICLE_EVIDENCE",

                    vehicleRisk =
                        false,
                )
            }

            return VehicleMovementEvaluation(
                decision =
                    StepMovementDecision.ACCEPT,

                reason =
                    if (strongPedestrian) {
                        "PEDESTRIAN_EVIDENCE"
                    } else {
                        "NO_VEHICLE_EVIDENCE"
                    },

                vehicleRisk =
                    false,
            )
        }
    }
}

internal data class VehicleMovementEvaluation(
    val decision: StepMovementDecision,
    val reason: String,
    val vehicleRisk: Boolean,
)