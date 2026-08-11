package com.devzyden.pedodevandroid.util.reliability

data class ReliabilityConfig(
    val family: DeviceFamily,
    val title: String,
    val description: String,
    val checklist: List<String>,
    val shouldRecommendSetup: Boolean,
)