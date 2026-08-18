package com.devzyden.pedodevandroid.util.debug

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log

object StepDiagnosticLog {

    @Volatile
    private var cachedProcessName: String? =
        null

    fun d(
        context: Context,
        tag: String,
        message: String,
    ) {
        Log.d(
            tag,
            "tsMs=${System.currentTimeMillis()} " +
                    "pid=${Process.myPid()} " +
                    "process=${processName(context)} " +
                    message,
        )
    }

    private fun processName(
        context: Context,
    ): String {
        cachedProcessName?.let {
            return it
        }

        val resolved =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Application.getProcessName()
            } else {
                val activityManager =
                    context.getSystemService(
                        Context.ACTIVITY_SERVICE,
                    ) as ActivityManager

                activityManager.runningAppProcesses
                    ?.firstOrNull {
                        it.pid == Process.myPid()
                    }
                    ?.processName
                    ?: context.packageName
            }

        cachedProcessName =
            resolved

        return resolved
    }
}
