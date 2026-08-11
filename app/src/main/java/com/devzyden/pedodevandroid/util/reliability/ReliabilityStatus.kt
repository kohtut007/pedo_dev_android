package com.devzyden.pedodevandroid.util.reliability

data class ReliabilityStatus(
    val notificationsEnabled: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val manufacturerSetupReviewed: Boolean,
)