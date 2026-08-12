package com.devzyden.pedodevandroid.util.reliability

data class ReliabilityStatus(
    val notificationsEnabled: Boolean,
    val androidBatteryOptimizationIgnored: Boolean,
    val manufacturerSetupReviewed: Boolean,
)