package com.devzyden.pedodevandroid.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.devzyden.pedodevandroid.data.local.dao.DailyStepDao
import com.devzyden.pedodevandroid.data.local.entity.DailyStepEntity

@Database(
    entities = [
        DailyStepEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class PedoDatabase :
    RoomDatabase() {

    abstract fun dailyStepDao():
            DailyStepDao

    companion object {
        private const val DATABASE_NAME = "pedodev.db"
        @Volatile
        private var INSTANCE:
                PedoDatabase? = null

        fun getInstance(
            context: Context,
        ): PedoDatabase {

            return INSTANCE
                ?: synchronized(this) {

                    INSTANCE
                        ?: Room
                            .databaseBuilder(
                                context.applicationContext,
                                PedoDatabase::class.java,
                                DATABASE_NAME,
                            )
                            .build()
                            .also {
                                INSTANCE = it
                            }
                }
        }
    }
}