package com.devzyden.pedodevandroid.data.preference

import android.content.Context

class TrackingPreference(
    context: Context,
) {

    private val prefs =
        context.applicationContext
            .getSharedPreferences(
                PREF_NAME,
                Context.MODE_PRIVATE,
            )

    var trackingEnabled: Boolean
        get() =
            prefs.getBoolean(
                KEY_TRACKING_ENABLED,
                false,
            )
        set(value) {
            prefs.edit()
                .putBoolean(
                    KEY_TRACKING_ENABLED,
                    value,
                )
                .apply()
        }

    /*
     * We cannot reliably read Xiaomi Autostart / Recents Lock
     * from standard Android APIs.
     *
     * This is therefore USER-CONFIRMED state.
     */
    var manufacturerSetupReviewed: Boolean
        get() =
            prefs.getBoolean(
                KEY_MANUFACTURER_SETUP_REVIEWED,
                false,
            )
        set(value) {
            prefs.edit()
                .putBoolean(
                    KEY_MANUFACTURER_SETUP_REVIEWED,
                    value,
                )
                .apply()
        }

    var manufacturerSetupPendingConfirmation: Boolean
        get() =
            prefs.getBoolean(
                KEY_MANUFACTURER_SETUP_PENDING_CONFIRMATION,
                false,
            )
        set(value) {
            prefs.edit()
                .putBoolean(
                    KEY_MANUFACTURER_SETUP_PENDING_CONFIRMATION,
                    value,
                )
                .apply()
        }

    var isVehicleActive: Boolean
        get() =
            prefs.getBoolean(
                KEY_IS_VEHICLE_ACTIVE,
                false,
            )
        set(value) {
            prefs.edit()
                .putBoolean(
                    KEY_IS_VEHICLE_ACTIVE,
                    value,
                )
                .apply()
        }

    companion object {

        private const val PREF_NAME =
            "tracking_preferences"

        private const val KEY_TRACKING_ENABLED =
            "tracking_enabled"

        private const val KEY_MANUFACTURER_SETUP_REVIEWED =
            "manufacturer_setup_reviewed"

        private const val KEY_MANUFACTURER_SETUP_PENDING_CONFIRMATION =
            "manufacturer_setup_pending_confirmation"

        private const val KEY_IS_VEHICLE_ACTIVE =
            "is_vehicle_active"
    }
}