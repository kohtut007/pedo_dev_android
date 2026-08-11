package com.devzyden.pedodevandroid.util.reliability

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.devzyden.pedodevandroid.data.preference.TrackingPreference

class ReliabilityStatusProvider(
    private val context: Context,
) {

    fun getStatus(): ReliabilityStatus {

        return ReliabilityStatus(
            notificationsEnabled =
                hasNotificationPermission(),

            batteryOptimizationIgnored =
                isIgnoringBatteryOptimizations(),

            manufacturerSetupReviewed =
                TrackingPreference(context)
                    .reliabilitySetupShown,
        )
    }

    private fun hasNotificationPermission(): Boolean {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.TIRAMISU
        ) {
            return true
        }

        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {

        val powerManager =
            context.getSystemService(
                Context.POWER_SERVICE,
            ) as PowerManager

        return powerManager
            .isIgnoringBatteryOptimizations(
                context.packageName,
            )
    }
}