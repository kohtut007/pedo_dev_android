package com.devzyden.pedodevandroid.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.devzyden.pedodevandroid.data.preference.TrackingPreference
import com.devzyden.pedodevandroid.data.service.StepTrackingForegroundService

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Log.i(TAG, "Received action: $action")
            
            val preference = TrackingPreference(context)
            if (preference.trackingEnabled) {
                Log.i(TAG, "Tracking enabled. Starting StepTrackingForegroundService.")
                try {
                    StepTrackingForegroundService.start(context)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start StepTrackingForegroundService", e)
                }
            } else {
                Log.i(TAG, "Tracking disabled. Service not started.")
            }
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}
