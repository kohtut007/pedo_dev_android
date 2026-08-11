package com.devzyden.pedodevandroid.util.reliability

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

object ReliabilitySettingsNavigator {

    fun openAppSettings(
        context: Context,
    ) {

        val intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse(
                    "package:${context.packageName}",
                ),
            )

        runCatching {
            context.startActivity(intent)
        }
    }

    fun openBatterySettings(
        context: Context,
    ) {

        val intent =
            Intent(
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            )

        runCatching {
            context.startActivity(intent)
        }.onFailure {
            openAppSettings(context)
        }
    }
}
