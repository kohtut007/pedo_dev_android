package com.devzyden.pedodevandroid.util.reliability

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

object ReliabilitySettingsNavigator {

    /*
     * Xiaomi:
     * Opens Settings home.
     *
     * User follows:
     * Apps > Permissions > Background autostart
     */
    fun openDeviceSettings(
        context: Context,
    ) {

        val intent =
            Intent(
                Settings.ACTION_SETTINGS,
            ).apply {

                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            }

        runCatching {
            context.startActivity(intent)
        }.onFailure {
            openAppSettings(context)
        }
    }

    /*
     * App-specific settings.
     *
     * Useful for notification/battery/app permissions.
     */
    fun openAppSettings(
        context: Context,
    ) {

        val intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse(
                    "package:${context.packageName}",
                ),
            ).apply {

                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            }

        runCatching {
            context.startActivity(intent)
        }
    }

    /*
     * Android Doze optimization settings.
     *
     * NOTE:
     * This is NOT guaranteed to be Xiaomi's
     * "No restrictions" screen.
     */
    fun openAndroidBatterySettings(
        context: Context,
    ) {

        val intent =
            Intent(
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
            ).apply {

                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            }

        runCatching {
            context.startActivity(intent)
        }.onFailure {
            openAppSettings(context)
        }
    }
}