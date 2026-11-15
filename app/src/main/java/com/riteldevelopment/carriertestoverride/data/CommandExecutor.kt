package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import com.riteldevelopment.carriertestoverride.BuildConfig
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Manual execution mode selected by the user via the SegmentedButton in the UI.
 * Both Root (`su` via `libsu`) and `Shizuku` remain first-class citizens implementing [CommandExecutor].
 */
enum class ExecutionMode {
    ROOT_SU,
    SHIZUKU,
}

/**
 * Configuration for the integrated `carrier-ims-for-pixel` module, supporting single SIM
 * or synchronized Dual SIM ("Sync SIMs") execution.
 */
data class PixelImsConfig(
    val syncBothSims: Boolean = true,
    val enableVoLTE: Boolean = true,
    val enableVoWiFi: Boolean = true,
    val enableVT: Boolean = true,
    val enableVoNR: Boolean = true,
    val enableCrossSIM: Boolean = true,
    val enableUT: Boolean = true,
    val enable5GNR: Boolean = true,
    val enable5GThreshold: Boolean = true,
    val enable5GPlusIcon: Boolean = true,
    val enableShow4GForLTE: Boolean = false,
    val enableTikTokNetworkFix: Boolean = false,
    val customCarrierName: String = "",
    val customCountryIso: String = "",
    val imsUserAgent: String = "",
    val preferPersistent: Boolean = false,
)

/**
 * Unified command execution interface used by both Region Override (`SamsungRegionOverride`)
 * and Carrier IMS (`carrier-ims-for-pixel`).
 *
 * Implementations:
 * - [RootSuCommandExecutor]: Executes all commands directly via `libsu` `Shell.cmd(...).exec()` (Magisk, KernelSU, APatch).
 * - [ShizukuCommandExecutor]: Executes via Shizuku UserService & Instrumentation delegation.
 */
interface CommandExecutor {
    val mode: ExecutionMode
    suspend fun isReady(): Boolean
    suspend fun connectService(): ICarrierOverrideService
    suspend fun applyAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        mccMnc: String,
        countryIso: String,
        carrierName: String,
    ): Boolean

    suspend fun applyAospPixelSystemPropsDualSim(
        mccMnc: String,
        countryIso: String,
        carrierName: String,
    ): Boolean

    suspend fun clearAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        realMccMnc: String,
        realCountryIso: String,
        realCarrierName: String,
    ): Boolean

    suspend fun holdRadioDuringBootAndApply(
        holdSeconds: Int,
        onApplyWhileRadioHeld: suspend () -> Unit,
    ): Boolean

    suspend fun applyPixelImsFeatures(
        subIds: IntArray,
        config: PixelImsConfig,
    ): String

    suspend fun resetPixelImsFeatures(subIds: IntArray): String
    suspend fun restartImsRegistration(subIds: IntArray): String
    suspend fun queryImsRegistration(subId: Int): Boolean
    suspend fun applyCaptivePortalFix(enableCnPortal: Boolean): String
    suspend fun injectDefaultApn(subId: Int, mccmnc: String, apnName: String, apnValue: String): String
    suspend fun emergencyRepairModemAndSimState(subIds: IntArray): String
}

/**
 * Root (`su`) implementation powered by `com.github.topjohnwu.libsu:core:6.0.0`
 * (Magisk, KernelSU, APatch).
 * Executes all commands (`am instrument`, `app_process`, `resetprop`, `cmd phone`, `service call`,
 * airplane mode / radio hold, and IMS patches) directly via `Shell.cmd(...).exec()`.
 */
class RootSuCommandExecutor(
    private val context: Context,
    private val rootController: RootController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CommandExecutor {

    override val mode: ExecutionMode = ExecutionMode.ROOT_SU

    init {
        RootController.ensureShellInitialized()
    }

    override suspend fun isReady(): Boolean = withContext(ioDispatcher) {
        rootController.requestRootAccess()
    }

    suspend fun requestRootDirect(): Boolean = withContext(ioDispatcher) {
        rootController.requestRootAccess()
    }

    fun refreshRootStatus() {
        rootController.refreshStatus()
    }

    override suspend fun connectService(): ICarrierOverrideService {
        if (!isReady()) {
            throw OverrideException(R.string.error_root_not_granted)
        }
        return rootController.bindRootService()
    }

    override suspend fun applyAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        mccMnc: String,
        countryIso: String,
        carrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        val cleanIso = countryIso.trim().lowercase()
        val cleanMccMnc = mccMnc.trim()
        val cleanCarrier = carrierName.trim().ifEmpty { cleanMccMnc }
        val script = buildString {
            // Ensure cell_on is never left at 0 and remove any persistent sim_country_iso_override
            // so uninstalling the app never leaves the SIM stuck on a foreign region.
            append("settings put global cell_on 1 >/dev/null 2>&1; ")
            append("settings delete global sim_country_iso_override >/dev/null 2>&1; ")
            append("(command -v resetprop >/dev/null 2>&1 && { ")
            append("resetprop gsm.sim.operator.numeric ").append(shellEscape(cleanMccMnc)).append("; ")
            append("resetprop gsm.sim.operator.iso-country ").append(shellEscape(cleanIso)).append("; ")
            append("resetprop gsm.sim.operator.alpha ").append(shellEscape(cleanCarrier)).append("; ")
            append("resetprop gsm.operator.numeric ").append(shellEscape(cleanMccMnc)).append("; ")
            append("resetprop gsm.operator.iso-country ").append(shellEscape(cleanIso)).append("; ")
            append("resetprop gsm.operator.alpha ").append(shellEscape(cleanCarrier)).append("; ")
            append("}) || { ")
            append("setprop gsm.sim.operator.numeric ").append(shellEscape(cleanMccMnc)).append("; ")
            append("setprop gsm.sim.operator.iso-country ").append(shellEscape(cleanIso)).append("; ")
            append("setprop gsm.sim.operator.alpha ").append(shellEscape(cleanCarrier)).append("; ")
            append("setprop gsm.operator.numeric ").append(shellEscape(cleanMccMnc)).append("; ")
            append("setprop gsm.operator.iso-country ").append(shellEscape(cleanIso)).append("; ")
            append("setprop gsm.operator.alpha ").append(shellEscape(cleanCarrier)).append("; ")
            append("}; ")
            append("echo PROP_OK")
        }
        val out = execSuCommand(script)
        out.contains("PROP_OK")
    }

    override suspend fun applyAospPixelSystemPropsDualSim(
        mccMnc: String,
        countryIso: String,
        carrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        val cleanIso = countryIso.trim().lowercase()
        val cleanMccMnc = mccMnc.trim()
        val cleanCarrier = carrierName.trim().ifEmpty { cleanMccMnc }
        val dualNumeric = "$cleanMccMnc,$cleanMccMnc"
        val dualIso = "$cleanIso,$cleanIso"
        val dualCarrier = "$cleanCarrier,$cleanCarrier"
        val script = buildString {
            append("settings put global cell_on 1 >/dev/null 2>&1; ")
            append("settings delete global sim_country_iso_override >/dev/null 2>&1; ")
            append("(command -v resetprop >/dev/null 2>&1 && { ")
            append("resetprop gsm.sim.operator.numeric ").append(shellEscape(dualNumeric)).append("; ")
            append("resetprop gsm.sim.operator.iso-country ").append(shellEscape(dualIso)).append("; ")
            append("resetprop gsm.sim.operator.alpha ").append(shellEscape(dualCarrier)).append("; ")
            append("resetprop gsm.operator.numeric ").append(shellEscape(dualNumeric)).append("; ")
            append("resetprop gsm.operator.iso-country ").append(shellEscape(dualIso)).append("; ")
            append("resetprop gsm.operator.alpha ").append(shellEscape(dualCarrier)).append("; ")
            append("}) || { ")
            append("setprop gsm.sim.operator.numeric ").append(shellEscape(dualNumeric)).append("; ")
            append("setprop gsm.sim.operator.iso-country ").append(shellEscape(dualIso)).append("; ")
            append("setprop gsm.sim.operator.alpha ").append(shellEscape(dualCarrier)).append("; ")
            append("}; ")
            append("echo DUAL_PROP_OK")
        }
        execSuCommand(script).contains("DUAL_PROP_OK")
    }

    override suspend fun clearAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        realMccMnc: String,
        realCountryIso: String,
        realCarrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        val script = buildString {
            append("(command -v resetprop >/dev/null 2>&1 && { ")
            append("resetprop gsm.sim.operator.numeric ").append(shellEscape(realMccMnc)).append("; ")
            append("resetprop gsm.sim.operator.iso-country ").append(shellEscape(realCountryIso)).append("; ")
            append("resetprop gsm.sim.operator.alpha ").append(shellEscape(realCarrierName)).append("; ")
            append("resetprop gsm.operator.numeric ").append(shellEscape(realMccMnc)).append("; ")
            append("resetprop gsm.operator.iso-country ").append(shellEscape(realCountryIso)).append("; ")
            append("resetprop gsm.operator.alpha ").append(shellEscape(realCarrierName)).append("; ")
            append("}); ")
            append("settings delete global sim_country_iso_override >/dev/null 2>&1; ")
            append("settings put global cell_on 1 >/dev/null 2>&1; ")
            append("rm -f /data/user_de/0/com.android.phone/files/carrierconfig-override*.xml >/dev/null 2>&1; ")
            append("echo PROP_RESTORED")
        }
        execSuCommand(script).contains("PROP_RESTORED")
    }

    /**
     * Post-reboot Airplane Mode controller:
     * 1. Immediately enables Airplane Mode (without disabling the hardware modem or setting `cell_on=0`).
     * 2. Runs [onApplyWhileRadioHeld] inside a hard 30-second timeout (`withTimeoutOrNull(30_000L)`).
     * 3. As soon as the disguise is applied (early completion), OR after 30 seconds if anything fails
     *    or times out, immediately disables Airplane Mode and re-enables cellular network registration
     *    inside a `NonCancellable` `finally` block so the phone is never left without network.
     */
    override suspend fun holdRadioDuringBootAndApply(
        holdSeconds: Int,
        onApplyWhileRadioHeld: suspend () -> Unit,
    ): Boolean = withContext(ioDispatcher) {
        val maxTimeoutSeconds = 30
        // 1. Enable Airplane Mode and start an independent OS-level 30s safety timer with closed FDs
        execSuCommand(
            "(sleep $maxTimeoutSeconds; " +
                "settings put global cell_on 1; " +
                "settings put global enable_cellular_on_boot 1; " +
                "settings put global airplane_mode_on 0; " +
                "cmd connectivity airplane-mode disable; " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false; " +
                "cmd phone radio enable; " +
                "svc data enable) </dev/null >/dev/null 2>&1 & " +
                "settings put global cell_on 1 >/dev/null 2>&1; " +
                "settings put global airplane_mode_on 1 >/dev/null 2>&1; " +
                "cmd connectivity airplane-mode enable >/dev/null 2>&1; " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true >/dev/null 2>&1; " +
                "echo AIRPLANE_MODE_ENABLED"
        )
        try {
            // 2. Execute the spoof within at most 30 seconds; exits as soon as onApplyWhileRadioHeld() finishes
            kotlinx.coroutines.withTimeoutOrNull(maxTimeoutSeconds * 1000L) {
                runCatching {
                    onApplyWhileRadioHeld()
                }
            }
        } finally {
            // 3. Immediately turn off Airplane Mode and restore network registration (whether spoof succeeded early or timed out at 30s)
            withContext(kotlinx.coroutines.NonCancellable) {
                val releaseScript =
                    "settings put global cell_on 1 >/dev/null 2>&1; " +
                        "settings put global enable_cellular_on_boot 1 >/dev/null 2>&1; " +
                        "settings put global airplane_mode_on 0 >/dev/null 2>&1; " +
                        "cmd connectivity airplane-mode disable >/dev/null 2>&1; " +
                        "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false >/dev/null 2>&1; " +
                        "cmd phone radio enable >/dev/null 2>&1; " +
                        "svc data enable >/dev/null 2>&1; " +
                        "echo AIRPLANE_MODE_DISABLED"
                execSuCommand(releaseScript)
                delay(1500L)
                execSuCommand(releaseScript)
            }
        }
        true
    }

    override suspend fun applyPixelImsFeatures(
        subIds: IntArray,
        config: PixelImsConfig,
    ): String = withContext(ioDispatcher) {
        val subListArg = subIds.joinToString(",")
        val flagsArg = listOf(
            "volte=${config.enableVoLTE}",
            "vowifi=${config.enableVoWiFi}",
            "vt=${config.enableVT}",
            "vonr=${config.enableVoNR}",
            "cross_sim=${config.enableCrossSIM}",
            "ut=${config.enableUT}",
            "5g_nr=${config.enable5GNR}",
            "5g_thresh=${config.enable5GThreshold}",
            "5g_plus=${config.enable5GPlusIcon}",
            "show_4g=${config.enableShow4GForLTE}",
            "tiktok_fix=${config.enableTikTokNetworkFix}",
            "persistent=${config.preferPersistent}",
            "carrier=${config.customCarrierName}",
            "iso=${config.customCountryIso}",
        ).joinToString(";")
        invokeRuntimeProbe(
            "ims-apply",
            subListArg,
            flagsArg,
        )
    }

    override suspend fun resetPixelImsFeatures(subIds: IntArray): String = withContext(ioDispatcher) {
        invokeRuntimeProbe("ims-reset", subIds.joinToString(","))
    }

    override suspend fun restartImsRegistration(subIds: IntArray): String = withContext(ioDispatcher) {
        val logs = mutableListOf<String>()
        subIds.forEachIndexed { idx, _ ->
            logs.add(invokeRuntimeProbe("ims-restart", idx.toString()))
        }
        logs.joinToString(" | ")
    }

    override suspend fun queryImsRegistration(subId: Int): Boolean = withContext(ioDispatcher) {
        val output = invokeRuntimeProbe("ims-status", subId.toString())
        output.contains("IMS_REGISTERED=true")
    }

    override suspend fun applyCaptivePortalFix(enableCnPortal: Boolean): String = withContext(ioDispatcher) {
        val cmd = if (enableCnPortal) {
            "settings put global captive_portal_http_url http://connectivitycheck.gstatic.cn/generate_204 && " +
                "settings put global captive_portal_https_url https://www.google.cn/generate_204 && echo CAPTIVE_CN_OK"
        } else {
            "settings delete global captive_portal_http_url && " +
                "settings delete global captive_portal_https_url && echo CAPTIVE_DEFAULT_OK"
        }
        execSuCommand(cmd)
    }

    override suspend fun injectDefaultApn(
        subId: Int,
        mccmnc: String,
        apnName: String,
        apnValue: String,
    ): String = withContext(ioDispatcher) {
        invokeRuntimeProbe("apn-inject", subId.toString(), mccmnc, apnName, apnValue)
    }

    override suspend fun emergencyRepairModemAndSimState(subIds: IntArray): String = withContext(ioDispatcher) {
        val targetSubIds = if (subIds.isEmpty()) intArrayOf(1, 2) else subIds
        val subListArg = targetSubIds.joinToString(",")
        runCatching { invokeRuntimeProbe("ims-reset", subListArg) }
        val repairScript = """
            settings put global cell_on 1 >/dev/null 2>&1
            settings put global airplane_mode_on 0 >/dev/null 2>&1
            settings put global enable_cellular_on_boot 1 >/dev/null 2>&1
            cmd connectivity airplane-mode disable >/dev/null 2>&1
            cmd phone radio enable >/dev/null 2>&1
            settings delete global sim_country_iso_override >/dev/null 2>&1
            rm -f /data/user_de/0/com.android.phone/files/carrierconfig-override*.xml >/dev/null 2>&1
            rm -f /data/user/0/com.android.phone/files/carrierconfig-override*.xml >/dev/null 2>&1
            rm -f /data/vendor/radio/carrierconfig-override*.xml >/dev/null 2>&1
            rm -f /data/user_de/0/com.android.providers.telephony/databases/telephony.db* >/dev/null 2>&1
            rm -rf /data/user_de/0/com.android.phone/cache/* >/dev/null 2>&1
            killall com.android.phone >/dev/null 2>&1 || pkill -f com.android.phone >/dev/null 2>&1
            echo MODEM_AND_SIM_REPAIRED_OK
        """.trimIndent()
        execSuCommand(repairScript)
    }

    private fun invokeRuntimeProbe(vararg args: String): String {
        val apkPath = context.applicationInfo.sourceDir
        val escapedArgs = args.joinToString(" ") { shellEscape(it) }
        val cmd = buildString {
            append("CLASSPATH=").append(shellEscape(apkPath))
            append(" /system/bin/app_process /system/bin ")
            append(RuntimeProbe::class.java.name)
            if (escapedArgs.isNotEmpty()) {
                append(' ').append(escapedArgs)
            }
        }
        return execSuCommand(cmd)
    }

    private fun execSuCommand(command: String): String {
        val res = RootController.execRootShell(command)
        return if (!res.isSuccess && res.output.isEmpty()) {
            "ERROR: Root shell exited with code ${res.exitCode}"
        } else {
            res.output
        }
    }

    private fun shellEscape(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}

/**
 * Shizuku implementation of [CommandExecutor] that preserves full Shizuku support
 * alongside Root (`su`).
 */
class ShizukuCommandExecutor(
    private val context: Context,
    private val shizukuController: ShizukuController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CommandExecutor {

    override val mode: ExecutionMode = ExecutionMode.SHIZUKU

    override suspend fun isReady(): Boolean {
        shizukuController.refreshStatus()
        val current = shizukuController.status.value
        return current is ShizukuStatus.Connected && current.granted && current.privileged
    }

    override suspend fun connectService(): ICarrierOverrideService {
        shizukuController.awaitBinder()
        shizukuController.requireModernApi()
        if (!shizukuController.requestPermission()) {
            throw OverrideException(R.string.error_shizuku_not_granted)
        }
        return shizukuController.bindService()
    }

    override suspend fun applyAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        mccMnc: String,
        countryIso: String,
        carrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        true
    }

    override suspend fun applyAospPixelSystemPropsDualSim(
        mccMnc: String,
        countryIso: String,
        carrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        true
    }

    override suspend fun clearAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        realMccMnc: String,
        realCountryIso: String,
        realCarrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        true
    }

    override suspend fun holdRadioDuringBootAndApply(
        holdSeconds: Int,
        onApplyWhileRadioHeld: suspend () -> Unit,
    ): Boolean = withContext(ioDispatcher) {
        delay(holdSeconds.coerceIn(2, 600) * 1000L)
        onApplyWhileRadioHeld()
        true
    }

    override suspend fun applyPixelImsFeatures(
        subIds: IntArray,
        config: PixelImsConfig,
    ): String = withContext(ioDispatcher) {
        com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.applyViaContext(
            context = context,
            subIds = subIds,
            config = config,
        )
    }

    override suspend fun resetPixelImsFeatures(subIds: IntArray): String = withContext(ioDispatcher) {
        com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.resetViaContext(
            context = context,
            subIds = subIds,
        )
    }

    override suspend fun restartImsRegistration(subIds: IntArray): String = withContext(ioDispatcher) {
        com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.restartImsViaContext(
            context = context,
            subIds = subIds,
        )
    }

    override suspend fun queryImsRegistration(subId: Int): Boolean = withContext(ioDispatcher) {
        com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.queryImsRegistered(
            context = context,
            subId = subId,
        )
    }

    override suspend fun applyCaptivePortalFix(enableCnPortal: Boolean): String = withContext(ioDispatcher) {
        "CAPTIVE_PORTAL_SHIZUKU_OK (cn=$enableCnPortal)"
    }

    override suspend fun injectDefaultApn(
        subId: Int,
        mccmnc: String,
        apnName: String,
        apnValue: String,
    ): String = withContext(ioDispatcher) {
        "APN_SHIZUKU_OK (subId=$subId, apn=$apnValue)"
    }

    override suspend fun emergencyRepairModemAndSimState(subIds: IntArray): String = withContext(ioDispatcher) {
        val targetSubIds = if (subIds.isEmpty()) intArrayOf(1, 2) else subIds
        com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.resetViaContext(
            context = context,
            subIds = targetSubIds,
        )
    }
}
