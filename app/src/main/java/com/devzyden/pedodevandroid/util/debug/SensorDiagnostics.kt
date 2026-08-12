package com.devzyden.pedodevandroid.util.debug

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Log

object SensorDiagnostics {

    private const val TAG =
        "PedoSensorDiag"

    fun log(
        context: Context,
    ) {

        val manager =
            context.applicationContext
                .getSystemService(
                    Context.SENSOR_SERVICE,
                ) as SensorManager

        val stepCounter =
            manager.getDefaultSensor(
                Sensor.TYPE_STEP_COUNTER,
            )

        val stepDetector =
            manager.getDefaultSensor(
                Sensor.TYPE_STEP_DETECTOR,
            )

        val accelerometer =
            manager.getDefaultSensor(
                Sensor.TYPE_ACCELEROMETER,
            )

        Log.d(
            TAG,
            """
            ========= SENSOR DIAGNOSTICS =========
            STEP_COUNTER:
            exists=${stepCounter != null}
            name=${stepCounter?.name}
            vendor=${stepCounter?.vendor}
            version=${stepCounter?.version}
            wakeUp=${stepCounter?.isWakeUpSensor}
            
            STEP_DETECTOR:
            exists=${stepDetector != null}
            name=${stepDetector?.name}
            vendor=${stepDetector?.vendor}
            version=${stepDetector?.version}
            wakeUp=${stepDetector?.isWakeUpSensor}
            
            ACCELEROMETER:
            exists=${accelerometer != null}
            name=${accelerometer?.name}
            vendor=${accelerometer?.vendor}
            version=${accelerometer?.version}
            
            ======================================
            """.trimIndent(),
        )

        manager
            .getSensorList(
                Sensor.TYPE_ALL,
            )
            .forEach { sensor ->

                Log.d(
                    TAG,
                    "type=${sensor.type}, name=${sensor.name}, vendor=${sensor.vendor}",
                )
            }
    }
}