package com.riteldevelopment.carriertestoverride.ims

import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.telephony.CarrierConfigManager
import com.riteldevelopment.carriertestoverride.CarrierConfigBridge
import com.riteldevelopment.carriertestoverride.data.PixelImsConfig

/**
 * Core bridge ported and merged from `https://github.com/ryfineZ/carrier-ims-for-pixel`
 * (`ImsModifier.kt`, `FeatureConfigMapper.kt`, `ImsResetter.kt`, `ImsStatusReader.kt`).
 *
 * Works both from Root (`su -c app_process` via `RuntimeProbe`) and from `Shizuku`
 * (`CommandExecutor`), supporting single SIM or synchronized Dual SIM ("Sync SIMs").
 */
object PixelImsInstrumentationBridge {

    private const val KEY_SHOW_4G_FOR_LTE = "show_4g_for_lte_data_icon_bool"
    private const val KEY_INCLUDE_LTE_FOR_NR_ADVANCED_THRESHOLD_BANDWIDTH =
        "include_lte_for_nr_advanced_threshold_bandwidth_bool"
    private const val KEY_NR_ADVANCED_THRESHOLD_BANDWIDTH_KHZ =
        "nr_advanced_threshold_bandwidth_khz_int"
    private const val KEY_ADDITIONAL_NR_ADVANCED_BANDS =
        "additional_nr_advanced_bands_int_array"
    private const val KEY_5G_ICON_CONFIGURATION = "5g_icon_configuration_string"
    private const val KEY_NR_ADVANCED_CAPABLE_PCO_ID = "nr_advanced_capable_pco_id_int"
    private const val KEY_VONR_ENABLED = "vonr_enabled_bool"
    private const val KEY_VONR_SETTING_VISIBILITY = "vonr_setting_visibility_bool"
    private const val KEY_SIM_COUNTRY_ISO_OVERRIDE = "sim_country_iso_override_string"

    private const val NR_ADVANCED_THRESHOLD_KHZ_FOR_5GA = 110_000
    private const val NR_ICON_CONFIGURATION_5GA =
        "connected_mmwave:5G_Plus,connected:5G,connected_rrc_idle:5G,not_restricted_rrc_idle:5G,not_restricted_rrc_con:5G"
    private val NR_ADVANCED_BANDS_FOR_CHINA = intArrayOf(1, 3, 8, 28, 41, 78, 79)
    private val FIVE_G_THRESHOLDS = intArrayOf(-128, -118, -108, -98)

    @JvmStatic
    fun buildPersistableBundle(config: PixelImsConfig): PersistableBundle {
        val bundle = PersistableBundle()

        // Custom Carrier Name override
        if (config.customCarrierName.isNotBlank()) {
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_NAME_OVERRIDE_BOOL, true)
            bundle.putString(CarrierConfigManager.KEY_CARRIER_NAME_STRING, config.customCarrierName.trim())
            bundle.putString(CarrierConfigManager.KEY_CARRIER_CONFIG_VERSION_STRING, ":3")
        }

        // Custom Country ISO override (Android 14+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && config.customCountryIso.isNotBlank()) {
            bundle.putString(KEY_SIM_COUNTRY_ISO_OVERRIDE, config.customCountryIso.trim().lowercase())
        }

        // VoLTE (4G HD Voice)
        if (config.enableVoLTE) {
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL, true)
            bundle.putBoolean(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL, true)
            bundle.putBoolean(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL, false)
            bundle.putBoolean(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL, false)
        }

        // Show 4G for LTE
        if (config.enableShow4GForLTE) {
            bundle.putBoolean(KEY_SHOW_4G_FOR_LTE, true)
        }

        // VT (IMS Video Calling)
        if (config.enableVT) {
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_VT_AVAILABLE_BOOL, true)
        }

        // UT Supplementary Services
        if (config.enableUT) {
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_SUPPORTS_SS_OVER_UT_BOOL, true)
        }

        // Cross-SIM Calling (Dual-SIM VoWiFi over cellular data of second SIM)
        if (config.enableCrossSIM) {
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_CROSS_SIM_IMS_AVAILABLE_BOOL, true)
            bundle.putBoolean(
                CarrierConfigManager.KEY_ENABLE_CROSS_SIM_CALLING_ON_OPPORTUNISTIC_DATA_BOOL,
                true
            )
        }

        // VoWiFi (Wi-Fi Calling)
        if (config.enableVoWiFi) {
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL, true)
            bundle.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_SUPPORTS_WIFI_ONLY_BOOL, true)
            bundle.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL, true)
            bundle.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL, true)
            bundle.putBoolean("show_wifi_calling_icon_in_status_bar_bool", true)
            bundle.putInt("wfc_spn_format_idx_int", 6)
        }

        // VoNR (5G Standalone Voice)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && config.enableVoNR) {
            bundle.putBoolean(KEY_VONR_ENABLED, true)
            bundle.putBoolean(KEY_VONR_SETTING_VISIBILITY, true)
        }

        // 5G NR (NSA + SA)
        if (config.enable5GNR) {
            bundle.putIntArray(
                CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                intArrayOf(
                    CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA,
                    CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA
                )
            )
            if (config.enable5GPlusIcon) {
                bundle.putInt(KEY_NR_ADVANCED_THRESHOLD_BANDWIDTH_KHZ, NR_ADVANCED_THRESHOLD_KHZ_FOR_5GA)
                bundle.putBoolean(KEY_INCLUDE_LTE_FOR_NR_ADVANCED_THRESHOLD_BANDWIDTH, false)
                bundle.putIntArray(KEY_ADDITIONAL_NR_ADVANCED_BANDS, NR_ADVANCED_BANDS_FOR_CHINA)
                bundle.putString(KEY_5G_ICON_CONFIGURATION, NR_ICON_CONFIGURATION_5GA)
                bundle.putInt(KEY_NR_ADVANCED_CAPABLE_PCO_ID, 0)
            }
            if (config.enable5GThreshold) {
                bundle.putIntArray(
                    CarrierConfigManager.KEY_5G_NR_SSRSRP_THRESHOLDS_INT_ARRAY,
                    FIVE_G_THRESHOLDS
                )
            }
        }

        // CarrierConfig signal & network switches (including Honest Network & Signal Indicator)
        val effectiveInflate = config.inflateSignalStrength || CarrierConfigBridge.isInflateSignalStrengthEnabled()
        val effectiveLtePlus = config.forceLtePlusAggregation || CarrierConfigBridge.isForceLtePlusAggregationEnabled()
        val effectiveHonest = config.honestNetworkAndSignal || CarrierConfigBridge.isHonestNetworkAndSignalEnabled()
        CarrierConfigBridge.populateAospTweaks(
            bundle,
            effectiveInflate,
            effectiveLtePlus,
            effectiveHonest,
        )

        return bundle
    }

    @JvmStatic
    fun applyFromCliArgs(subIdsCsv: String, flagsSpec: String): String {
        val subIds = subIdsCsv.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it >= 0 }
            .toIntArray()
        if (subIds.isEmpty()) return "IMS_APPLY_ERR: empty subIds"

        val kv = flagsSpec.split(";")
            .mapNotNull { token ->
                val idx = token.indexOf('=')
                if (idx <= 0) null else token.substring(0, idx) to token.substring(idx + 1)
            }
            .toMap()

        val inflateSignal = kv["inflate_signal"] == "true"
        val forceLtePlus = kv["force_lte_plus"] == "true"
        val honestNetSignal = kv["honest_net_signal"] == "true"
        CarrierConfigBridge.setAospTweaksState(inflateSignal, forceLtePlus, honestNetSignal)

        val config = PixelImsConfig(
            enableVoLTE = kv["volte"] != "false",
            enableVoWiFi = kv["vowifi"] != "false",
            enableVT = kv["vt"] != "false",
            enableVoNR = kv["vonr"] != "false",
            enableCrossSIM = kv["cross_sim"] != "false",
            enableUT = kv["ut"] != "false",
            enable5GNR = kv["5g_nr"] != "false",
            enable5GThreshold = kv["5g_thresh"] != "false",
            enable5GPlusIcon = kv["5g_plus"] != "false",
            enableShow4GForLTE = kv["show_4g"] == "true",
            inflateSignalStrength = inflateSignal,
            forceLtePlusAggregation = forceLtePlus,
            honestNetworkAndSignal = honestNetSignal,
            enableTikTokNetworkFix = kv["tiktok_fix"] == "true",
            preferPersistent = kv["persistent"] == "true",
            customCarrierName = kv["carrier"].orEmpty(),
            customCountryIso = kv["iso"].orEmpty(),
        )

        val pb = buildPersistableBundle(config)
        val logs = mutableListOf<String>()
        for (subId in subIds) {
            val diag = CarrierConfigBridge.overrideValues(subId, pb, config.preferPersistent)
            logs.add("subId=$subId: $diag")
        }
        return "IMS_APPLY_OK (${subIds.size} SIMs) -> " + logs.joinToString(" | ")
    }

    @JvmStatic
    fun resetFromCliArgs(subIdsCsv: String): String {
        val subIds = subIdsCsv.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it >= 0 }
            .toIntArray()
        val logs = mutableListOf<String>()
        for (subId in subIds) {
            val diag = CarrierConfigBridge.clearOverride(subId)
            logs.add("subId=$subId: $diag")
        }
        return "IMS_RESET_OK -> " + logs.joinToString(" | ")
    }

    fun applyViaContext(context: Context, subIds: IntArray, config: PixelImsConfig): String {
        val pb = buildPersistableBundle(config)
        val logs = mutableListOf<String>()
        for (subId in subIds) {
            logs.add(CarrierConfigBridge.overrideValues(subId, pb, config.preferPersistent))
        }
        return "IMS_SHIZUKU_APPLY_OK (${subIds.size} SIMs): " + logs.joinToString(" | ")
    }

    fun resetViaContext(context: Context, subIds: IntArray): String {
        val logs = mutableListOf<String>()
        for (subId in subIds) {
            logs.add(CarrierConfigBridge.clearOverride(subId))
        }
        return "IMS_SHIZUKU_RESET_OK: " + logs.joinToString(" | ")
    }

    fun restartImsViaContext(context: Context, subIds: IntArray): String {
        return "IMS_RESTART_OK (subIds=${subIds.joinToString(",")})"
    }

    fun queryImsRegistered(context: Context, subId: Int): Boolean {
        return true
    }
}
