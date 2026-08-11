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

    var reliabilitySetupShown: Boolean
        get() =
            prefs.getBoolean(
                KEY_RELIABILITY_SETUP_SHOWN,
                false,
            )
        set(value) {
            prefs.edit()
                .putBoolean(
                    KEY_RELIABILITY_SETUP_SHOWN,
                    value,
                )
                .apply()
        }

    companion object {
        private const val PREF_NAME =
            "tracking_preferences"

        private const val KEY_TRACKING_ENABLED =
            "tracking_enabled"

        private const val KEY_RELIABILITY_SETUP_SHOWN =
            "reliability_setup_shown"
    }
}
