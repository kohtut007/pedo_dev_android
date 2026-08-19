package com.devzyden.pedodevandroid.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.service.StepTrackingForegroundService
import com.devzyden.pedodevandroid.data.step.StepCounterStateStore
import com.devzyden.pedodevandroid.databinding.ActivityMainBinding
import com.devzyden.pedodevandroid.util.reliability.DeviceFamily
import com.devzyden.pedodevandroid.util.reliability.DeviceReliabilityProvider
import com.devzyden.pedodevandroid.util.reliability.ReliabilitySettingsNavigator
import com.devzyden.pedodevandroid.util.reliability.ReliabilityStatusProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.text.NumberFormat

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val viewModel: HomeViewModel by viewModels()

    private lateinit var trackingPreference: TrackingPreference

    private var trackingStartInProgress =
        false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {

        /*
         * ACTIVITY_RECOGNITION is required for TYPE_STEP_COUNTER.
         *
         * POST_NOTIFICATIONS is optional for tracking itself.
         * A user denying notifications must never disable
         * background step tracking.
         */
        if (hasActivityRecognitionPermission()) {

            startStepTracking()

        } else {

            showPermissionRequiredDialog()
        }
    }

    override fun onCreate(
        savedInstanceState: Bundle?,
    ) {
        super.onCreate(
            savedInstanceState,
        )

        binding = ActivityMainBinding.inflate(
            layoutInflater,
        )

        setContentView(
            binding.root,
        )

        trackingPreference = TrackingPreference(
            this,
        )

        setupListeners()

        observeUiState()

        restoreTrackingIfNeeded()

        updateReliabilityCard()
    }

    override fun onResume() {
        super.onResume()

        updateReliabilityCard()

        maybeConfirmManufacturerSetup()
    }

    private fun setupListeners() {

        binding.btnStartTracking.setOnClickListener {

            if (trackingPreference.trackingEnabled) {

                showStopTrackingDialog()

            } else {

                requestRequiredPermissionsThenStart()
            }
        }

        binding.btnReviewBackgroundSettings.setOnClickListener {

            showManufacturerSetupDialog()
        }

        binding.btnBatterySettings.setOnClickListener {

            trackingPreference.manufacturerSetupPendingConfirmation = true

            ReliabilitySettingsNavigator.openAppInfo(
                this,
            )
        }

        binding.btnConfirmManufacturerSetup.setOnClickListener {

            trackingPreference.manufacturerSetupReviewed = true

            trackingPreference.manufacturerSetupPendingConfirmation = false

            updateReliabilityCard()
        }
    }

    private fun observeUiState() {

        lifecycleScope.launch {

            repeatOnLifecycle(
                Lifecycle.State.STARTED,
            ) {

                viewModel.uiState.collect { state ->

                    render(
                        state,
                    )
                }
            }
        }
    }

    private fun restoreTrackingIfNeeded() {

        if (!trackingPreference.trackingEnabled) {
            return
        }

        if (!hasActivityRecognitionPermission()) {

            trackingPreference.trackingEnabled = false

            viewModel.setTrackingStopped()

            return
        }

        viewModel.initializeTracking()

        StepTrackingForegroundService.start(
            this,
        )
    }

    private fun requestRequiredPermissionsThenStart() {

        val permissions =
            requiredPermissions()

        if (permissions.isEmpty()) {

            startStepTracking()

            return
        }

        permissionLauncher.launch(
            permissions.toTypedArray(),
        )
    }
    private fun startStepTracking() {

        if (trackingStartInProgress) {
            return
        }

        trackingStartInProgress =
            true

        lifecycleScope.launch {

            try {

                /*
                 * A user-disabled interval is not process-death recovery.
                 * Start a fresh hardware baseline so those steps cannot be
                 * imported when tracking is intentionally re-enabled.
                 */
                StepCounterStateStore(
                    applicationContext,
                ).clearCounterBaseline()

                trackingPreference.trackingEnabled = true

                viewModel.initializeTracking()

                StepTrackingForegroundService.start(
                    this@MainActivity,
                )

                updateReliabilityCard()

                maybeShowManufacturerSetup()

            } finally {

                trackingStartInProgress =
                    false
            }
        }
    }

    private fun stopStepTracking() {

        trackingPreference.trackingEnabled = false

        viewModel.setTrackingStopped()

        StepTrackingForegroundService.stop(
            this,
        )

        updateReliabilityCard()
    }

    private fun showStopTrackingDialog() {

        MaterialAlertDialogBuilder(this).setTitle(
            "Stop step tracking?",
        ).setMessage(
            "New steps will not be recorded until tracking is started again. Existing history will remain.",
        ).setNegativeButton(
            "Cancel",
            null,
        ).setPositiveButton(
            "Stop",
        ) { _, _ ->

            stopStepTracking()
        }.show()
    }

    private fun showPermissionRequiredDialog() {

        MaterialAlertDialogBuilder(this).setTitle(
            "Permissions required",
        ).setMessage(
            "Physical activity permission is required to count steps. Notification permission is required to keep tracking visible while the app is running in the background.",
        ).setPositiveButton(
            "OK",
            null,
        ).show()
    }

    private fun maybeShowManufacturerSetup() {

        val config = DeviceReliabilityProvider.config()

        if (config.family != DeviceFamily.XIAOMI) {
            return
        }

        if (trackingPreference.manufacturerSetupReviewed) {
            return
        }

        showManufacturerSetupDialog()
    }

    private fun showManufacturerSetupDialog() {

        val config = DeviceReliabilityProvider.config()

        if (config.family != DeviceFamily.XIAOMI) {

            ReliabilitySettingsNavigator.openAppInfo(
                this,
            )

            return
        }

        MaterialAlertDialogBuilder(this).setTitle(
            "Keep step tracking active",
        ).setMessage(
            """
                On Xiaomi, Redmi and POCO devices:

                1. Enable Autostart

                2. Open Power / Battery usage
                   → Select No restrictions

                3. Keep Notifications enabled

                4. Lock PedoDev in Recents if available

                These settings help step tracking continue after the app is removed from Recents.
                """.trimIndent(),
        ).setPositiveButton(
            "Open App Info",
        ) { _, _ ->

            trackingPreference.manufacturerSetupPendingConfirmation = true

            ReliabilitySettingsNavigator.openAppInfo(
                this,
            )
        }.setNegativeButton(
            "Later",
            null,
        ).show()
    }

    private fun maybeConfirmManufacturerSetup() {

        val config = DeviceReliabilityProvider.config()

        if (config.family != DeviceFamily.XIAOMI) {
            return
        }

        if (!trackingPreference.manufacturerSetupPendingConfirmation) {
            return
        }

        if (trackingPreference.manufacturerSetupReviewed) {

            trackingPreference.manufacturerSetupPendingConfirmation = false

            return
        }

        MaterialAlertDialogBuilder(this).setTitle(
            "Xiaomi setup completed?",
        ).setMessage(
            """
                Have you completed these settings?

                • Autostart enabled
                • Battery usage set to No restrictions
                • Notifications enabled
                • App locked in Recents if available
                """.trimIndent(),
        ).setNegativeButton(
            "Not yet",
        ) { _, _ ->

            updateReliabilityCard()
        }.setPositiveButton(
            "Yes, completed",
        ) { _, _ ->

            trackingPreference.manufacturerSetupReviewed = true

            trackingPreference.manufacturerSetupPendingConfirmation = false

            updateReliabilityCard()
        }.show()
    }

    private fun updateReliabilityCard() {

        val config = DeviceReliabilityProvider.config()

        val status = ReliabilityStatusProvider(
            this,
        ).getStatus()

        binding.tvReliabilityTitle.text = config.title

        binding.tvReliabilityMessage.text = config.description

        binding.tvNotificationStatus.text = if (status.notificationsEnabled) {
            "✓ Notifications enabled"
        } else {
            "○ Notifications required"
        }

        when (config.family) {

            DeviceFamily.XIAOMI -> {

                binding.tvBatteryStatus.text = if (status.manufacturerSetupReviewed) {
                    "✓ Xiaomi background setup reviewed"
                } else {
                    "○ Xiaomi background setup requires review"
                }

                binding.tvManufacturerChecklist.text = """
                    Recommended:
                    • Enable Background autostart
                    • Set battery usage to No restrictions
                    • Lock the app in Recents/background if available
                    """.trimIndent()

                binding.btnReviewBackgroundSettings.text = "Review Xiaomi setup"

                binding.btnBatterySettings.text = "Open App Info"

                binding.btnConfirmManufacturerSetup.text = if (status.manufacturerSetupReviewed) {
                    "Setup reviewed"
                } else {
                    "I've completed setup"
                }

                binding.cardBackgroundReliability.visibility = View.VISIBLE
            }

            else -> {

                binding.tvBatteryStatus.text = if (status.androidBatteryOptimizationIgnored) {
                    "✓ Android battery optimization adjusted"
                } else {
                    "○ Battery optimization managed by system"
                }

                binding.tvManufacturerChecklist.text = config.checklist.joinToString(
                    separator = "\n",
                ) { item ->
                    "• $item"
                }

                binding.btnReviewBackgroundSettings.text = "Review settings"

                binding.btnBatterySettings.text = "Open App Info"

                binding.btnConfirmManufacturerSetup.text = if (status.manufacturerSetupReviewed) {
                    "Setup reviewed"
                } else {
                    "Done"
                }

                binding.cardBackgroundReliability.visibility = View.VISIBLE
            }
        }
    }

    private fun render(
        state: HomeUiState,
    ) {

        val formatter = NumberFormat.getIntegerInstance()

        val formattedSteps = formatter.format(
            state.displayedSteps,
        )

        val formattedGoal = formatter.format(
            state.dailyGoal,
        )

        val formattedRemaining = formatter.format(
            state.remainingSteps,
        )

        binding.tvStepCount.text = formattedSteps

        binding.tvGoalProgress.text =
            if (
                state.recoveredUnvalidatedSteps > 0
            ) {
                "of $formattedGoal validated steps"
            } else {
                "of $formattedGoal steps"
            }

        binding.progressSteps.max = state.dailyGoal

        binding.progressSteps.progress = state.steps.coerceIn(
            0,
            state.dailyGoal,
        )

        binding.tvProgressPercent.text = "${state.progressPercent}%"

        binding.tvRemaining.text = "$formattedRemaining remaining"

        binding.tvStatus.text = state.statusMessage

        binding.tvTrackingHint.text = when {

            !state.sensorSupported -> {
                "This device does not provide a compatible step counter sensor."
            }

            state.recoveredUnvalidatedSteps > 0 -> {
                val recovered =
                    formatter.format(
                        state.recoveredUnvalidatedSteps,
                    )

                "$recovered steps were recovered after tracking was interrupted. " +
                        "They are shown in the total but excluded from validated goal progress because historical movement could not be checked."
            }

            state.isTracking && state.steps == 0 -> {
                "Keep the phone with you and walk normally. The hardware sensor may take a short time to deliver its first reading."
            }

            state.isTracking -> {
                "Step tracking is active. Keep the notification running for reliable background tracking."
            }

            else -> {
                "Enable step tracking to start counting your daily movement."
            }
        }

        binding.btnStartTracking.text = if (state.isTracking) {
            "Stop tracking"
        } else {
            "Enable Step Tracking"
        }

        binding.btnStartTracking.isEnabled = state.sensorSupported
    }

/*    private fun hasRequiredPermissions(): Boolean {

        return hasActivityRecognitionPermission() && hasNotificationPermission()
    }*/

    private fun requiredPermissions(): List<String> {

        val permissions =
            mutableListOf<String>()

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            !hasActivityRecognitionPermission()
        ) {

            permissions +=
                Manifest.permission.ACTIVITY_RECOGNITION
        }

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasNotificationPermission()
        ) {

            permissions +=
                Manifest.permission.POST_NOTIFICATIONS
        }

        return permissions
    }

    private fun hasActivityRecognitionPermission(): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true
        }

        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACTIVITY_RECOGNITION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasNotificationPermission(): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true
        }

        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isActivityRecognitionGrantedFromResult(
        result: Map<String, Boolean>,
    ): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true
        }

        return result[Manifest.permission.ACTIVITY_RECOGNITION] == true || hasActivityRecognitionPermission()
    }

    private fun isNotificationGrantedFromResult(
        result: Map<String, Boolean>,
    ): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true
        }

        return result[Manifest.permission.POST_NOTIFICATIONS] == true || hasNotificationPermission()
    }
}
