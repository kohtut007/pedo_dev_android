package com.devzyden.pedodevandroid.util.reliability

import android.os.Build

object DeviceReliabilityProvider {

    fun deviceFamily(): DeviceFamily {

        val manufacturer =
            Build.MANUFACTURER.lowercase()

        val brand =
            Build.BRAND.lowercase()

        return when {

            manufacturer.contains("xiaomi") ||
                    brand.contains("xiaomi") ||
                    brand.contains("redmi") ||
                    brand.contains("poco") -> {
                DeviceFamily.XIAOMI
            }

            manufacturer.contains("samsung") ||
                    brand.contains("samsung") -> {
                DeviceFamily.SAMSUNG
            }

            manufacturer.contains("oppo") ||
                    brand.contains("oppo") -> {
                DeviceFamily.OPPO
            }

            manufacturer.contains("vivo") ||
                    brand.contains("vivo") ||
                    brand.contains("iqoo") -> {
                DeviceFamily.VIVO
            }

            manufacturer.contains("realme") ||
                    brand.contains("realme") -> {
                DeviceFamily.REALME
            }

            manufacturer.contains("oneplus") ||
                    brand.contains("oneplus") -> {
                DeviceFamily.ONEPLUS
            }

            manufacturer.contains("infinix") ||
                    brand.contains("infinix") -> {
                DeviceFamily.INFINIX
            }

            manufacturer.contains("tecno") ||
                    brand.contains("tecno") -> {
                DeviceFamily.TECNO
            }

            else -> {
                DeviceFamily.OTHER
            }
        }
    }

    fun config(): ReliabilityConfig {

        return when (deviceFamily()) {

            DeviceFamily.XIAOMI -> {

                ReliabilityConfig(
                    family =
                        DeviceFamily.XIAOMI,

                    title =
                        "Xiaomi background tracking setup",

                    description =
                        "Xiaomi, Redmi and POCO devices may stop step tracking after the app is removed from Recents. Complete these settings for reliable background tracking.",

                    checklist =
                        listOf(
                            "Enable Background autostart",
                            "Set battery usage to No restrictions",
                            "Allow step tracking notifications",
                            "Lock the app in Recents/background if available",
                        ),

                    shouldRecommendSetup =
                        true,
                )
            }

            DeviceFamily.SAMSUNG -> {
                ReliabilityConfig(
                    family = DeviceFamily.SAMSUNG,
                    title = "Keep step tracking active",
                    description =
                        "Samsung may put rarely used apps to sleep to reduce battery usage.",
                    checklist = listOf(
                        "Allow notifications",
                        "Allow unrestricted battery use if tracking stops",
                        "Keep PedoDev out of Sleeping apps",
                        "Keep PedoDev out of Deep sleeping apps",
                    ),
                    shouldRecommendSetup = true,
                )
            }

            DeviceFamily.OPPO -> {
                ReliabilityConfig(
                    family = DeviceFamily.OPPO,
                    title = "Improve background tracking",
                    description =
                        "Your OPPO device may optimize background apps.",
                    checklist = listOf(
                        "Allow notifications",
                        "Allow background activity",
                        "Enable Auto launch if available",
                        "Remove battery restrictions if tracking stops",
                    ),
                    shouldRecommendSetup = true,
                )
            }

            DeviceFamily.VIVO -> {
                ReliabilityConfig(
                    family = DeviceFamily.VIVO,
                    title = "Improve background tracking",
                    description =
                        "Your vivo or iQOO device may restrict background activity.",
                    checklist = listOf(
                        "Allow notifications",
                        "Enable Autostart if available",
                        "Allow background power usage",
                        "Remove battery restrictions if tracking stops",
                    ),
                    shouldRecommendSetup = true,
                )
            }

            DeviceFamily.REALME -> {
                ReliabilityConfig(
                    family = DeviceFamily.REALME,
                    title = "Improve background tracking",
                    description =
                        "Your realme device may optimize apps running in the background.",
                    checklist = listOf(
                        "Allow notifications",
                        "Allow background activity",
                        "Enable Auto launch if available",
                        "Set battery usage to unrestricted if needed",
                    ),
                    shouldRecommendSetup = true,
                )
            }

            DeviceFamily.ONEPLUS -> {
                ReliabilityConfig(
                    family = DeviceFamily.ONEPLUS,
                    title = "Improve background tracking",
                    description =
                        "Battery optimization may limit long-running background tracking.",
                    checklist = listOf(
                        "Allow notifications",
                        "Allow background activity",
                        "Review battery optimization",
                    ),
                    shouldRecommendSetup = true,
                )
            }

            DeviceFamily.INFINIX,
            DeviceFamily.TECNO -> {
                ReliabilityConfig(
                    family = deviceFamily(),
                    title = "Improve background tracking",
                    description =
                        "Battery management may occasionally limit long-running tracking.",
                    checklist = listOf(
                        "Allow notifications",
                        "Allow background activity",
                        "Review battery optimization if tracking stops",
                    ),
                    shouldRecommendSetup = true,
                )
            }

            DeviceFamily.OTHER -> {
                ReliabilityConfig(
                    family = DeviceFamily.OTHER,
                    title = "Background tracking",
                    description =
                        "Step tracking is configured for standard Android background behavior.",
                    checklist = listOf(
                        "Allow physical activity access",
                        "Keep notifications enabled",
                    ),
                    shouldRecommendSetup = false,
                )
            }
        }
    }
}