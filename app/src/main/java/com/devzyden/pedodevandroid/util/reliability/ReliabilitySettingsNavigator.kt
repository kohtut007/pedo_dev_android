package com.devzyden.pedodevandroid.util.reliability

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

object ReliabilitySettingsNavigator {

    /**
     * Best default for PedoDev background setup.
     *
     * Opens this app's system "App info" page.
     *
     * On the tested Xiaomi/Redmi device this screen exposes:
     * - Autostart
     * - Notifications
     * - Permissions
     * - Power / battery usage
     */
    fun openAppInfo(
        context: Context,
    ) {

        val appInfoIntent =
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

            context.startActivity(
                appInfoIntent,
            )

        }.onFailure {

            openGeneralSettings(
                context,
            )
        }
    }

    /**
     * Generic Android battery optimization settings.
     *
     * Keep this separate because Xiaomi's
     * "No restrictions" UI may live under App info > Power.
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

            context.startActivity(
                intent,
            )

        }.onFailure {

            openAppInfo(
                context,
            )
        }
    }

    private fun openGeneralSettings(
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

            context.startActivity(
                intent,
            )
        }
    }
}