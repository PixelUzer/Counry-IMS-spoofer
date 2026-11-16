package com.riteldevelopment.carriertestoverride.data

import android.os.Build
import java.util.Locale

/**
 * Identifies the Android firmware family so telephony and CarrierConfig bridges can adapt between
 * Samsung One UI, Google Pixel Stock ROM, and AOSP-based custom ROMs.
 *
 * Google Pixel factory builds are explicitly treated as first-class Stock ROMs ([FirmwareType.PIXEL_STOCK])
 * alongside Samsung One UI, while custom AOSP distributions (LineageOS, PixelOS, Evolution X, crDroid, etc.)
 * are classified under [FirmwareType.AOSP_CUSTOM].
 */
enum class FirmwareType {
    SAMSUNG_ONEUI,
    PIXEL_STOCK,
    AOSP_CUSTOM,
}

data class FirmwareProfile(
    val type: FirmwareType,
    val displayName: String,
    val isStockRom: Boolean,
    val isAospBased: Boolean,
    val romVersionLabel: String,
) {
    /**
     * Samsung's CarrierConfigLoader caches the SIM country ISO separately and requires a warm-up write
     * before clearing transient overrides. AOSP and Pixel Stock clear transient overrides directly with
     * `overrideConfig(subId, null, false)` and may not emit a redundant broadcast on warm-up.
     */
    val requiresSamsungCountryCacheWarmup: Boolean
        get() = type == FirmwareType.SAMSUNG_ONEUI

    /**
     * Whether `ICarrierConfigLoader.overrideConfig` can be invoked directly from root (`uid 0`) or shell
     * without requiring Samsung's package-matched instrumentation workaround.
     */
    val supportsDirectCarrierConfigBinder: Boolean
        get() = isAospBased

    fun summaryLabel(): String =
        if (romVersionLabel.isNotBlank()) "$displayName · $romVersionLabel" else displayName

    companion object {
        /**
         * Detects specifically Samsung One UI firmware via the presence of the system class
         * `com.samsung.android.feature.SemFloatingFeature` or a non-empty system property
         * `ro.build.version.oneui` (rather than `Build.MANUFACTURER` alone), so custom AOSP ROMs
         * running on Samsung devices are treated as AOSP rather than One UI.
         */
        @JvmStatic
        fun isSamsungOneUi(
            sysPropReader: (String) -> String = ::readSystemProperty,
            classChecker: (String) -> Boolean = ::hasSystemClass,
        ): Boolean {
            val oneUiVersion = sysPropReader("ro.build.version.oneui").trim()
            if (oneUiVersion.isNotEmpty()) return true
            return classChecker("com.samsung.android.feature.SemFloatingFeature")
        }

        fun detect(
            manufacturer: String = Build.MANUFACTURER.orEmpty(),
            brand: String = Build.BRAND.orEmpty(),
            model: String = Build.MODEL.orEmpty(),
            sysPropReader: (String) -> String = ::readSystemProperty,
            classChecker: (String) -> Boolean = ::hasSystemClass,
        ): FirmwareProfile {
            val oneUiVersion = sysPropReader("ro.build.version.oneui").trim()
            if (isSamsungOneUi(sysPropReader, classChecker)) {
                val label = if (oneUiVersion.isNotEmpty()) "One UI $oneUiVersion" else "Samsung One UI"
                return FirmwareProfile(
                    type = FirmwareType.SAMSUNG_ONEUI,
                    displayName = "Samsung One UI (Stock)",
                    isStockRom = true,
                    isAospBased = false,
                    romVersionLabel = label,
                )
            }

            val customRomMarker = listOf(
                "ro.lineage.version" to "LineageOS",
                "ro.pixelexperience.version" to "PixelExperience",
                "ro.pixelos.version" to "PixelOS",
                "ro.evolution.version" to "Evolution X",
                "ro.crdroid.version" to "crDroid",
                "ro.pa.version" to "Paranoid Android",
                "ro.arrow.version" to "ArrowOS",
                "ro.modversion" to "AOSP Custom",
            ).firstNotNullOfOrNull { (key, name) ->
                val value = sysPropReader(key).trim()
                if (value.isNotEmpty()) "$name ($value)" else null
            }

            val isGoogleHardware = manufacturer.equals("Google", ignoreCase = true) ||
                brand.equals("google", ignoreCase = true) ||
                model.lowercase(Locale.ROOT).startsWith("pixel")

            if (isGoogleHardware && customRomMarker == null) {
                val buildId = Build.ID.orEmpty().ifEmpty { "Stock" }
                return FirmwareProfile(
                    type = FirmwareType.PIXEL_STOCK,
                    displayName = "Google Pixel (Stock ROM)",
                    isStockRom = true,
                    isAospBased = true,
                    romVersionLabel = "Pixel Stock · $buildId",
                )
            }

            return FirmwareProfile(
                type = FirmwareType.AOSP_CUSTOM,
                displayName = customRomMarker ?: "AOSP ROM",
                isStockRom = false,
                isAospBased = true,
                romVersionLabel = customRomMarker ?: "AOSP Android ${Build.VERSION.RELEASE}",
            )
        }

        private fun readSystemProperty(key: String): String = runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getMethod = clazz.getMethod("get", String::class.java, String::class.java)
            (getMethod.invoke(null, key, "") as? String).orEmpty()
        }.getOrDefault("")

        private fun hasSystemClass(className: String): Boolean = runCatching {
            Class.forName(className)
            true
        }.getOrDefault(false)
    }
}
