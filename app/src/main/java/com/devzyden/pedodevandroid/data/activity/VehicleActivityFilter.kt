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
 * TYPE_STEP_COUNTER remains the ONLY source of step counts.
 *
 * This class never creates steps.
 *
 * Strategy:
 *
 * 1. Activity Transition API
 *    - Primary / sticky source for IN_VEHICLE and ON_BICYCLE.
 *    - Vehicle state stays blocked until the corresponding EXIT.
 *
 * 2. Activity Sampling API
 *    - Secondary evidence.
 *    - Helps when tracking starts while the user is already inside a car.
 *    - Helps detect vehicle state before a transition callback arrives.
 *
 * 3. WALKING / ON_FOOT never directly generates steps.
 */
class VehicleActivityFilter(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    private val trackingPreference =
        com.devzyden.pedodevandroid.data.preference.TrackingPreference(appContext)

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
     * Authoritative Transition API states.
     */
    private var transitionVehicleActive =
        false

    private var transitionBicycleActive =
        false

    /*
     * Sampling API provisional vehicle state.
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
     * Do not reset this when leaving a vehicle.
     * StepSensorTracker uses this timestamp to invalidate pending
     * steps that overlapped vehicle evidence.
     */
    private var lastVehicleEvidenceElapsedMs =
        0L

    /*
     * Current unresolved evidence.
     *
     * Unlike lastVehicleEvidenceElapsedMs this CAN be cleared
     * after an authoritative EXIT or sufficiently strong
     * pedestrian evidence.
     */
    private var unresolvedVehicleEvidenceElapsedMs =
        0L

    private var lastSamplingResultElapsedMs =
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
     * Compatibility property for any existing debug/UI code.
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

            if (trackingPreference.isVehicleActive) {
                samplingVehicleBlocked = true
                consecutiveVehicleSamples = REQUIRED_VEHICLE_SAMPLES
                lastVehicleEvidenceElapsedMs = SystemClock.elapsedRealtime()
                Log.i(TAG, "Restored vehicle active state from preferences.")
            }

            started = true
            recognitionAvailable = true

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
             * Sampling-only block should not remain forever if
             * Google Play Services stops delivering classifications.
             *
             * An active Transition block above never expires here.
             */
            if (
                samplingVehicleBlocked &&
                lastVehicleEvidenceElapsedMs > 0L &&
                now - lastVehicleEvidenceElapsedMs >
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

            if (evaluated.vehicleRisk != trackingPreference.isVehicleActive) {
                trackingPreference.isVehicleActive = evaluated.vehicleRisk
            }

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

                                    markVehicleEvidenceLocked(
                                        now,
                                    )

                                    Log.i(
                                        TAG,
                                        "TRANSITION ENTER: IN_VEHICLE",
                                    )
                                }

                                ActivityTransition
                                    .ACTIVITY_TRANSITION_EXIT -> {

                                    transitionVehicleActive =
                                        false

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

                                    markVehicleEvidenceLocked(
                                        now,
                                    )

                                    Log.i(
                                        TAG,
                                        "TRANSITION ENTER: ON_BICYCLE",
                                    )
                                }

                                ActivityTransition
                                    .ACTIVITY_TRANSITION_EXIT -> {

                                    transitionBicycleActive =
                                        false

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
             * Always prioritize vehicle evidence.
             *
             * Activity Recognition may report overlapping activities.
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

                consecutiveOnFootSamples =
                    0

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

                consecutiveOnFootSamples =
                    0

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
             * Never let a noisy ON_FOOT sample override an active
             * Transition IN_VEHICLE / ON_BICYCLE boundary.
             */
            if (
                transitionVehicleActive ||
                transitionBicycleActive
            ) {

                consecutiveOnFootSamples =
                    0

                return
            }

            if (
                onFootConfidence >=
                STRONG_ON_FOOT_CONFIDENCE
            ) {

                if (
                    lastOnFootCandidateAtElapsedMs == 0L ||
                    now -
                    lastOnFootCandidateAtElapsedMs >
                    ON_FOOT_SAMPLE_WINDOW_MS
                ) {

                    consecutiveOnFootSamples =
                        1

                } else {

                    consecutiveOnFootSamples +=
                        1
                }

                lastOnFootCandidateAtElapsedMs =
                    now

                consecutiveVehicleSamples =
                    0

                /*
                 * Require repeated pedestrian evidence before
                 * clearing provisional vehicle uncertainty.
                 */
                if (
                    consecutiveOnFootSamples >=
                    REQUIRED_ON_FOOT_SAMPLES &&
                    (
                            lastVehicleEvidenceElapsedMs == 0L ||
                                    now -
                                    lastVehicleEvidenceElapsedMs >=
                                    MIN_TIME_AFTER_VEHICLE_EVIDENCE_MS
                            )
                ) {

                    if (samplingVehicleBlocked) {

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
             * STILL / UNKNOWN / TILTING intentionally do not
             * clear a vehicle block.
             *
             * This is essential for stop-and-go traffic.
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
         * Clear the provisional sampling state so genuine walking
         * can resume without waiting for several additional samples.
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
    }

    private fun markVehicleEvidenceLocked(
        nowElapsedMs: Long,
    ) {

        lastVehicleEvidenceElapsedMs =
            nowElapsedMs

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
        }
    }

    private fun resetRecognitionStateLocked() {

        transitionVehicleActive =
            false

        transitionBicycleActive =
            false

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
         * Sampling is secondary only.
         *
         * Transition API remains the primary sticky vehicle signal.
         */
        private const val SAMPLING_INTERVAL_MS =
            10_000L

        /*
         * Strong single sample:
         * immediately provisional vehicle.
         */
        private const val HIGH_VEHICLE_CONFIDENCE =
            75

        /*
         * Moderate vehicle evidence:
         * hold steps and wait for another sample.
         */
        private const val MODERATE_VEHICLE_CONFIDENCE =
            55

        private const val STRONG_ON_FOOT_CONFIDENCE =
            70

        private const val REQUIRED_VEHICLE_SAMPLES =
            2

        private const val REQUIRED_ON_FOOT_SAMPLES =
            2

        private const val VEHICLE_SAMPLE_WINDOW_MS =
            25_000L

        private const val ON_FOOT_SAMPLE_WINDOW_MS =
            30_000L

        private const val INITIAL_CLASSIFICATION_WARMUP_MS =
            15_000L

        private const val UNCERTAIN_VEHICLE_HOLD_MS =
            20_000L

        private const val MIN_TIME_AFTER_VEHICLE_EVIDENCE_MS =
            12_000L

        private const val SAMPLING_RESULT_FRESH_MS =
            25_000L

        /*
         * Safety valve only for Sampling API.
         *
         * Transition vehicle state never expires here.
         */
        private const val SAMPLING_BLOCK_STALE_MS =
            180_000L

        /**
         * Pure movement decision used by snapshot() and unit tests.
         *
         * Does not credit steps. TYPE_STEP_COUNTER remains the
         * only production step source.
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

            if (transitionVehicleActive) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.REJECT,

                    reason =
                        "TRANSITION_IN_VEHICLE",

                    vehicleRisk =
                        true,
                )
            }

            if (transitionBicycleActive) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.REJECT,

                    reason =
                        "TRANSITION_ON_BICYCLE",

                    vehicleRisk =
                        true,
                )
            }

            if (samplingVehicleBlocked) {

                return VehicleMovementEvaluation(
                    decision =
                        StepMovementDecision.REJECT,

                    reason =
                        "SAMPLING_VEHICLE_CONFIRMED",

                    vehicleRisk =
                        true,
                )
            }

            val unresolvedVehicleRisk =
                unresolvedVehicleEvidenceElapsedMs > 0L &&
                        nowElapsedMs -
                        unresolvedVehicleEvidenceElapsedMs <=
                        UNCERTAIN_VEHICLE_HOLD_MS

            if (unresolvedVehicleRisk) {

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
             * Tracking often starts while the user is already in a
             * vehicle. Wait for the first sampling result before
             * treating hardware deltas as walking.
             *
             * Bound the wait so missing Activity Recognition cannot
             * permanently block genuine walking.
             */
            val awaitingFirstSample =
                samplingRequestActive &&
                        lastSamplingResultElapsedMs == 0L &&
                        nowElapsedMs -
                        startedAtElapsedMs <
                        INITIAL_CLASSIFICATION_WARMUP_MS +
                        SAMPLING_RESULT_FRESH_MS

            if (awaitingFirstSample) {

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