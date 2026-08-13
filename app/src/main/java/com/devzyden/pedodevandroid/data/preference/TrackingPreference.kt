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

    companion object {

        private const val PREF_NAME =
            "tracking_preferences"

        private const val KEY_TRACKING_ENABLED =
            "tracking_enabled"

        private const val KEY_MANUFACTURER_SETUP_REVIEWED =
            "manufacturer_setup_reviewed"
    }
}