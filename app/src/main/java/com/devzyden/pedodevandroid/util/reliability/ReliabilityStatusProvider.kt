package com.devzyden.pedodevandroid.util.reliability

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.devzyden.pedodevandroid.data.preference.TrackingPreference

class ReliabilityStatusProvider(
    context: Context,
) {

    private val appContext =
        context.applicationContext

    fun getStatus(): ReliabilityStatus {

        return ReliabilityStatus(
            notificationsEnabled =
                hasNotificationPermission(),

            androidBatteryOptimizationIgnored =
                isIgnoringAndroidBatteryOptimizations(),

            manufacturerSetupReviewed =
                TrackingPreference(
                    appContext,
                ).manufacturerSetupReviewed,
        )
    }

    private fun hasNotificationPermission(): Boolean {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.TIRAMISU
        ) {
            return true
        }

        return ContextCompat
            .checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringAndroidBatteryOptimizations():
            Boolean {

        val powerManager =
            appContext.getSystemService(
                Context.POWER_SERVICE,
            ) as PowerManager

        return powerManager
            .isIgnoringBatteryOptimizations(
                appContext.packageName,
            )
    }
}