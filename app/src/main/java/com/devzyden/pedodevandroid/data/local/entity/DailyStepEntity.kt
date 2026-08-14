package com.devzyden.pedodevandroid.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(
    tableName = "daily_steps",
)
data class DailyStepEntity(

    @PrimaryKey
    @ColumnInfo(name = "date")
    val date: String,

    @ColumnInfo(name = "step_count")
    val stepCount: Int,

    @ColumnInfo(name = "last_updated_at")
    val lastUpdatedAt: Long,
)