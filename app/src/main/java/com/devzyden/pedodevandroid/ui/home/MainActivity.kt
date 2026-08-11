package com.devzyden.pedodevandroid.ui.home

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.devzyden.pedodevandroid.R
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.service.StepTrackingForegroundService
import com.devzyden.pedodevandroid.databinding.ActivityMainBinding
import com.devzyden.pedodevandroid.util.reliability.DeviceReliabilityProvider
import com.devzyden.pedodevandroid.util.reliability.ReliabilitySettingsNavigator
import com.devzyden.pedodevandroid.util.reliability.ReliabilityStatusProvider
import kotlinx.coroutines.launch
import java.text.NumberFormat

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val viewModel: HomeViewModel by viewModels()

    private lateinit var trackingPreference: TrackingPreference

    private lateinit var reliabilityStatusProvider: ReliabilityStatusProvider

    private var lastShownErrorMessage: String? = null

    private val activityRecognitionPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->

            if (granted) {
                requestNotificationPermissionIfNeeded()
            } else {
                Toast.makeText(
                    this,
                    "Physical activity access is required to verify your steps.",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->

            if (!granted) {
                Toast.makeText(
                    this,
                    "Step tracking can continue, but progress will not appear in your notification drawer.",
                    Toast.LENGTH_LONG,
                ).show()
            }

            enableTracking()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding =
            ActivityMainBinding.inflate(layoutInflater)

        setContentView(binding.root)

        trackingPreference =
            TrackingPreference(this)

        reliabilityStatusProvider =
            ReliabilityStatusProvider(this)

        setupListeners()
        observeUiState()
        restoreTrackingIfNeeded()
    }

    override fun onStart() {
        super.onStart()

        if (trackingPreference.trackingEnabled) {
            viewModel.startVisibleRefresh()
        }
    }

    override fun onResume() {
        super.onResume()

        if (trackingPreference.trackingEnabled) {
            updateReliabilityCard()
        }
    }

    override fun onStop() {
        viewModel.stopVisibleRefresh()
        super.onStop()
    }

    private fun setupListeners() {

        binding.btnStartTracking.setOnClickListener {
            requestPermissionsAndStartTracking()
        }

        binding.btnRefresh.setOnClickListener {
            viewModel.refreshSteps()
        }

        binding.btnReviewBackgroundSettings.setOnClickListener {
            trackingPreference.reliabilitySetupShown = true

            ReliabilitySettingsNavigator.openAppSettings(
                this,
            )

            Toast.makeText(
                this,
                "Review notifications, background activity, autostart, and battery usage if available.",
                Toast.LENGTH_LONG,
            ).show()
        }

        binding.btnBatterySettings.setOnClickListener {
            ReliabilitySettingsNavigator.openBatterySettings(
                this,
            )
        }

        binding.btnDismissReliability.setOnClickListener {
            trackingPreference.reliabilitySetupShown = true

            binding.cardBackgroundReliability.visibility =
                View.GONE
        }
    }

    private fun observeUiState() {

        lifecycleScope.launch {

            repeatOnLifecycle(
                Lifecycle.State.STARTED,
            ) {

                viewModel.uiState.collect { state ->
                    render(state)
                }
            }
        }
    }

    private fun restoreTrackingIfNeeded() {

        if (!trackingPreference.trackingEnabled) {
            updateReliabilityCard()
            return
        }

        if (!hasActivityRecognitionPermission()) {
            trackingPreference.trackingEnabled = false
            updateReliabilityCard()
            return
        }

        viewModel.initializeTracking()

        if (hasNotificationPermission()) {
            startForegroundServiceSafely()
        }

        updateReliabilityCard()
    }

    private fun requestPermissionsAndStartTracking() {

        if (!hasActivityRecognitionPermission()) {
            requestActivityRecognitionPermission()
            return
        }

        requestNotificationPermissionIfNeeded()
    }

    private fun requestActivityRecognitionPermission() {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            requestNotificationPermissionIfNeeded()
            return
        }

        activityRecognitionPermissionLauncher.launch(
            Manifest.permission.ACTIVITY_RECOGNITION,
        )
    }

    private fun requestNotificationPermissionIfNeeded() {

        if (hasNotificationPermission()) {
            enableTracking()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(
                Manifest.permission.POST_NOTIFICATIONS,
            )
        } else {
            enableTracking()
        }
    }

    private fun enableTracking() {

        trackingPreference.trackingEnabled = true

        viewModel.initializeTracking()

        if (hasNotificationPermission()) {
            startForegroundServiceSafely()
        }

        updateReliabilityCard()
    }

    private fun startForegroundServiceSafely() {

        runCatching {
            StepTrackingForegroundService.start(
                this,
            )
        }.onFailure { error ->

            Toast.makeText(
                this,
                error.message
                    ?: "Unable to start step progress notification.",
                Toast.LENGTH_LONG,
            ).show()
        }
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

    private fun updateReliabilityCard() {

        val config =
            DeviceReliabilityProvider.config()

        if (!trackingPreference.trackingEnabled) {
            binding.cardBackgroundReliability.visibility =
                View.GONE

            return
        }

        if (
            !config.shouldRecommendSetup &&
            trackingPreference.reliabilitySetupShown
        ) {
            binding.cardBackgroundReliability.visibility =
                View.GONE

            return
        }

        val status =
            reliabilityStatusProvider.getStatus()

        binding.tvReliabilityTitle.text =
            config.title

        binding.tvReliabilityMessage.text =
            config.description

        binding.tvNotificationStatus.text =
            if (status.notificationsEnabled) {
                "✓ Notifications enabled"
            } else {
                "○ Notifications need attention"
            }

        binding.tvNotificationStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (status.notificationsEnabled) {
                    R.color.status_active
                } else {
                    R.color.text_secondary
                },
            ),
        )

        binding.tvBatteryStatus.text =
            if (status.batteryOptimizationIgnored) {
                "✓ Battery optimization adjusted"
            } else {
                "○ Battery optimization may restrict tracking"
            }

        binding.tvBatteryStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (status.batteryOptimizationIgnored) {
                    R.color.status_active
                } else {
                    R.color.text_secondary
                },
            ),
        )

        binding.tvManufacturerChecklist.text =
            config.checklist.joinToString(
                separator = "\n",
            ) { item ->
                "• $item"
            }

        binding.cardBackgroundReliability.visibility =
            View.VISIBLE
    }

    private fun render(
        state: HomeUiState,
    ) {

        val formattedSteps =
            NumberFormat.getIntegerInstance()
                .format(
                    state.steps,
                )

        binding.tvStepCount.text =
            formattedSteps

        binding.progressSteps.progress =
            state.steps.coerceAtMost(
                DAILY_GOAL,
            )

        binding.tvGoalProgress.text =
            "$formattedSteps / 8,000 steps"

        val remaining =
            (DAILY_GOAL - state.steps)
                .coerceAtLeast(0)

        binding.tvRemaining.text =
            if (remaining == 0) {
                "Daily goal reached 🎉"
            } else {
                "${
                    NumberFormat
                        .getIntegerInstance()
                        .format(
                            remaining,
                        )
                } steps remaining"
            }

        binding.tvStatus.text =
            if (trackingPreference.trackingEnabled) {
                state.statusMessage
            } else {
                "Step tracking is not enabled"
            }

        binding.tvLastUpdated.text =
            state.lastUpdated
                ?.let { updatedTime ->
                    "Last updated: $updatedTime"
                }
                ?: "Last updated: —"

        binding.btnStartTracking.visibility =
            if (
                trackingPreference.trackingEnabled &&
                state.isTracking
            ) {
                View.GONE
            } else {
                View.VISIBLE
            }

        binding.btnStartTracking.isEnabled =
            !state.isLoading

        binding.btnStartTracking.text =
            if (state.isLoading) {
                "Starting…"
            } else {
                "Enable Step Tracking"
            }

        binding.btnRefresh.visibility =
            if (trackingPreference.trackingEnabled) {
                View.VISIBLE
            } else {
                View.GONE
            }

        binding.btnRefresh.isEnabled =
            state.isTracking &&
                    !state.isLoading &&
                    !state.isRefreshing

        binding.btnRefresh.text =
            if (state.isRefreshing) {
                "Updating…"
            } else {
                "Refresh Steps"
            }

        updateStatusIndicator(
            state,
        )

        showErrorIfNeeded(
            state,
        )
    }

    private fun updateStatusIndicator(
        state: HomeUiState,
    ) {

        val statusColor =
            if (
                trackingPreference.trackingEnabled &&
                state.isTracking
            ) {
                R.color.status_active
            } else {
                R.color.status_inactive
            }

        binding.statusIndicator.backgroundTintList =
            ColorStateList.valueOf(
                ContextCompat.getColor(
                    this,
                    statusColor,
                ),
            )
    }

    private fun showErrorIfNeeded(
        state: HomeUiState,
    ) {

        val message =
            state.errorMessage
                ?: return

        if (message == lastShownErrorMessage) {
            return
        }

        lastShownErrorMessage =
            message

        Toast.makeText(
            this,
            message,
            Toast.LENGTH_SHORT,
        ).show()
    }

    companion object {

        private const val DAILY_GOAL =
            8_000
    }
}