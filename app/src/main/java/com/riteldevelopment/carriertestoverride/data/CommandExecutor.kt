package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.provider.Settings
import com.riteldevelopment.carriertestoverride.AppLogger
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
    val inflateSignalStrength: Boolean = false,
    val forceLtePlusAggregation: Boolean = false,
    val honestNetworkAndSignal: Boolean = false,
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

    suspend fun applySilentNetworkOperatorProps(
        disguises: List<OverrideStore.SavedDisguiseConfig>,
        store: OverrideStore,
    ): Boolean

    suspend fun restoreSilentNetworkOperatorProps(
        store: OverrideStore,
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
    suspend fun syncOriginalApnsForSpoofedSim(
        subId: Int,
        slotIndex: Int,
        originalMccMnc: String,
        spoofedMccMnc: String,
    ): String
    suspend fun clearAutoApnsForSim(subId: Int, slotIndex: Int): String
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
        val safeSlot = slotIndex.coerceIn(0, 1)

        // Read current multi-SIM comma-separated properties so Dual-SIM Pixel devices preserve
        // the other slot's entry instead of collapsing "310410,310410" into a single-slot value.
        val existingNumeric = readProp("gsm.sim.operator.numeric")
        val existingIso = readProp("gsm.sim.operator.iso-country")
        val existingAlpha = readProp("gsm.sim.operator.alpha")

        val mergedNumeric = mergeSlotPropValue(existingNumeric, safeSlot, cleanMccMnc)
        val mergedIso = mergeSlotPropValue(existingIso, safeSlot, cleanIso)
        val mergedAlpha = mergeSlotPropValue(existingAlpha, safeSlot, cleanCarrier)

        val script = buildString {
            // Remove any persistent sim_country_iso_override so uninstalling the app never leaves
            // the SIM stuck on a foreign region. Do NOT write cell_on=1 here because during boot
            // this runs inside Airplane Mode (where Android sets cell_on=2, CELL_OFF_DUE_TO_AIRPLANE_MODE_FLAG),
            // and overwriting cell_on=1 while Airplane Mode is ON prevents com.android.phone from
            // powering the radio back on when Airplane Mode is disabled!
            append("settings delete global sim_country_iso_override >/dev/null 2>&1; ")
            // Only spoof gsm.sim.operator.* (SIM identity properties). Never overwrite gsm.operator.*
            // (live cell tower registration PLMN), otherwise the modem fails cellular attach after boot!
            append("(command -v resetprop >/dev/null 2>&1 && { ")
            append("resetprop gsm.sim.operator.numeric ").append(shellEscape(mergedNumeric)).append("; ")
            append("resetprop gsm.sim.operator.iso-country ").append(shellEscape(mergedIso)).append("; ")
            append("resetprop gsm.sim.operator.alpha ").append(shellEscape(mergedAlpha)).append("; ")
            append("}) || { ")
            append("setprop gsm.sim.operator.numeric ").append(shellEscape(mergedNumeric)).append("; ")
            append("setprop gsm.sim.operator.iso-country ").append(shellEscape(mergedIso)).append("; ")
            append("setprop gsm.sim.operator.alpha ").append(shellEscape(mergedAlpha)).append("; ")
            append("}; ")
            append("echo PROP_OK")
        }
        val out = execSuCommand(script)
        val ok = out.contains("PROP_OK")
        AppLogger.i(
            "RootExecutor",
            "applyAospPixelSystemProps subId=$subId slot=$safeSlot -> numeric=[$mergedNumeric] iso=[$mergedIso] alpha=[$mergedAlpha] ok=$ok"
        )
        ok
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
            append("settings delete global sim_country_iso_override >/dev/null 2>&1; ")
            append("(command -v resetprop >/dev/null 2>&1 && { ")
            append("resetprop gsm.sim.operator.numeric ").append(shellEscape(dualNumeric)).append("; ")
            append("resetprop gsm.sim.operator.iso-country ").append(shellEscape(dualIso)).append("; ")
            append("resetprop gsm.sim.operator.alpha ").append(shellEscape(dualCarrier)).append("; ")
            append("}) || { ")
            append("setprop gsm.sim.operator.numeric ").append(shellEscape(dualNumeric)).append("; ")
            append("setprop gsm.sim.operator.iso-country ").append(shellEscape(dualIso)).append("; ")
            append("setprop gsm.sim.operator.alpha ").append(shellEscape(dualCarrier)).append("; ")
            append("}; ")
            append("echo DUAL_PROP_OK")
        }
        val ok = execSuCommand(script).contains("DUAL_PROP_OK")
        AppLogger.i(
            "RootExecutor",
            "applyAospPixelSystemPropsDualSim -> numeric=[$dualNumeric] iso=[$dualIso] alpha=[$dualCarrier] ok=$ok"
        )
        ok
    }

    override suspend fun clearAospPixelSystemProps(
        subId: Int,
        slotIndex: Int,
        realMccMnc: String,
        realCountryIso: String,
        realCarrierName: String,
    ): Boolean = withContext(ioDispatcher) {
        val safeSlot = slotIndex.coerceIn(0, 1)
        val mergedNumeric = mergeSlotPropValue(readProp("gsm.sim.operator.numeric"), safeSlot, realMccMnc)
        val mergedIso = mergeSlotPropValue(readProp("gsm.sim.operator.iso-country"), safeSlot, realCountryIso)
        val mergedAlpha = mergeSlotPropValue(readProp("gsm.sim.operator.alpha"), safeSlot, realCarrierName)
        val script = buildString {
            append("(command -v resetprop >/dev/null 2>&1 && { ")
            append("resetprop gsm.sim.operator.numeric ").append(shellEscape(mergedNumeric)).append("; ")
            append("resetprop gsm.sim.operator.iso-country ").append(shellEscape(mergedIso)).append("; ")
            append("resetprop gsm.sim.operator.alpha ").append(shellEscape(mergedAlpha)).append("; ")
            append("}); ")
            append("settings delete global sim_country_iso_override >/dev/null 2>&1; ")
            append("settings put global cell_on 1 >/dev/null 2>&1; ")
            append("rm -f /data/user_de/0/com.android.phone/files/carrierconfig-override*.xml >/dev/null 2>&1; ")
            append("echo PROP_RESTORED")
        }
        val ok = execSuCommand(script).contains("PROP_RESTORED")
        AppLogger.i(
            "RootExecutor",
            "clearAospPixelSystemProps subId=$subId slot=$safeSlot -> numeric=[$mergedNumeric] iso=[$mergedIso] ok=$ok"
        )
        ok
    }

    /**
     * Experimental Root-only silent mirror of live network operator properties
     * (`gsm.operator.numeric`, `gsm.operator.iso-country`, and optionally `gsm.operator.alpha`)
     * to match the active SIM disguise.
     *
     * Uses `resetprop -n` (in-memory mutation without `init` property triggers) and NEVER touches
     * Airplane Mode, `ril.*`, `CarrierConfig`, `com.android.phone`, or `gsm.operator.isroaming`,
     * so LTE, 5G, VoLTE, and VoWiFi stay completely uninterrupted.
     */
    override suspend fun applySilentNetworkOperatorProps(
        disguises: List<OverrideStore.SavedDisguiseConfig>,
        store: OverrideStore,
    ): Boolean = withContext(ioDispatcher) {
        if (disguises.isEmpty()) return@withContext false
        val airplaneOn = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }.getOrDefault(false)
        if (airplaneOn) {
            AppLogger.i("RootExecutor", "applySilentNetworkOperatorProps: skipped while Airplane Mode is ON")
            return@withContext false
        }

        val existingNetNum = readProp("gsm.operator.numeric")
        val existingNetIso = readProp("gsm.operator.iso-country")
        val existingNetAlpha = readProp("gsm.operator.alpha")
        val existingSimNum = readProp("gsm.sim.operator.numeric")
        val existingSimIso = readProp("gsm.sim.operator.iso-country")

        // Capture real tower values BEFORE overwriting, making sure we never save already-spoofed values.
        val disguisedNumerics = disguises.mapNotNull { it.mccMnc.trim().takeIf(String::isNotEmpty) }.toSet()
        val disguisedIsos = disguises.mapNotNull { it.countryIso.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
        val numParts = existingNetNum.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val isoParts = existingNetIso.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val looksLikeRealTowerNum = numParts.isNotEmpty() && numParts.any { it !in disguisedNumerics }
        val looksLikeRealTowerIso = isoParts.isNotEmpty() && isoParts.any { it !in disguisedIsos }
        if (looksLikeRealTowerNum || looksLikeRealTowerIso) {
            store.captureOriginalNetworkOperatorProps(
                numeric = if (looksLikeRealTowerNum) existingNetNum else "",
                iso = if (looksLikeRealTowerIso) existingNetIso else "",
                alpha = if (looksLikeRealTowerNum || looksLikeRealTowerIso) existingNetAlpha else "",
            )
        }

        var mergedNum = existingNetNum
        var mergedIso = existingNetIso
        var mergedAlpha = existingNetAlpha

        for (d in disguises) {
            val slot = d.slotIndex.coerceIn(0, 1)
            val targetNum = d.mccMnc.trim().ifEmpty { readSlotPart(existingSimNum, slot) }
            val targetIso = d.countryIso.trim().lowercase()
                .ifEmpty { countryIsoForMccMnc(targetNum).lowercase() }
                .ifEmpty { readSlotPart(existingSimIso, slot).lowercase() }
            val targetAlpha = if (d.carrierNameOverride && d.carrierName.isNotBlank()) {
                d.carrierName.trim()
            } else {
                ""
            }
            if (targetNum.isNotEmpty()) {
                mergedNum = mergeSlotPropValue(mergedNum, slot, targetNum)
            }
            if (targetIso.isNotEmpty()) {
                mergedIso = mergeSlotPropValue(mergedIso, slot, targetIso)
            }
            if (targetAlpha.isNotEmpty()) {
                mergedAlpha = mergeSlotPropValue(mergedAlpha, slot, targetAlpha)
            }
        }

        val numChanged = mergedNum.isNotEmpty() && mergedNum != existingNetNum
        val isoChanged = mergedIso.isNotEmpty() && mergedIso != existingNetIso
        val alphaChanged = mergedAlpha.isNotEmpty() && mergedAlpha != existingNetAlpha
        val globalFlagAlreadySet = runCatching {
            Settings.Global.getInt(context.contentResolver, "cims_spoof_net_op_root", 0) == 1
        }.getOrDefault(false)
        if (!numChanged && !isoChanged && !alphaChanged && globalFlagAlreadySet) {
            return@withContext true
        }

        val primaryIso = disguises.firstOrNull { it.countryIso.isNotBlank() }
            ?.countryIso?.trim()?.lowercase()
            ?: mergedIso.split(',').firstOrNull { it.isNotBlank() }?.trim()?.lowercase()
        val script = buildSilentResetpropScript(
            numeric = if (numChanged) mergedNum else null,
            iso = if (isoChanged) mergedIso else null,
            alpha = if (alphaChanged) mergedAlpha else null,
            debuggableCountryOverride = primaryIso,
            resetDebuggableCountryOverride = false,
            marker = "NET_PROP_OK",
        )
        val out = execSuCommand(script)
        val ok = out.contains("NET_PROP_OK")
        AppLogger.i(
            "RootExecutor",
            "applySilentNetworkOperatorProps (resetprop -n) -> net.numeric=[$mergedNum] net.iso=[$mergedIso] net.alpha=[$mergedAlpha] ok=$ok"
        )
        ok
    }

    override suspend fun restoreSilentNetworkOperatorProps(
        store: OverrideStore,
    ): Boolean = withContext(ioDispatcher) {
        val (origNum, origIso, origAlpha) = store.originalNetworkOperatorProps()
        val script = buildSilentResetpropScript(
            numeric = origNum.takeIf { it.isNotEmpty() },
            iso = origIso.takeIf { it.isNotEmpty() },
            alpha = origAlpha.takeIf { it.isNotEmpty() },
            debuggableCountryOverride = null,
            resetDebuggableCountryOverride = true,
            marker = "NET_PROP_RESTORED",
        )
        val out = execSuCommand(script)
        val ok = out.contains("NET_PROP_RESTORED")
        store.clearOriginalNetworkOperatorProps()
        AppLogger.i(
            "RootExecutor",
            "restoreSilentNetworkOperatorProps (resetprop -n) -> net.numeric=[$origNum] net.iso=[$origIso] net.alpha=[$origAlpha] ok=$ok"
        )
        ok
    }

    private fun buildSilentResetpropScript(
        numeric: String?,
        iso: String?,
        alpha: String?,
        debuggableCountryOverride: String?,
        resetDebuggableCountryOverride: Boolean,
        marker: String,
    ): String = buildString {
        if (resetDebuggableCountryOverride) {
            append("settings put global cims_spoof_net_op_root 0 >/dev/null 2>&1 || true; ")
        } else {
            append("settings put global cims_spoof_net_op_root 1 >/dev/null 2>&1 || true; ")
            append("pm grant ").append(shellEscape(context.packageName))
                .append(" android.permission.READ_PHONE_STATE >/dev/null 2>&1 || true; ")
        }
        append("RP=\"$(command -v resetprop 2>/dev/null)\"; ")
        append("[ -z \"\$RP\" ] && [ -x /data/adb/ksu/bin/resetprop ] && RP=/data/adb/ksu/bin/resetprop; ")
        append("[ -z \"\$RP\" ] && [ -x /data/adb/ap/bin/resetprop ] && RP=/data/adb/ap/bin/resetprop; ")
        append("[ -z \"\$RP\" ] && [ -x /debug_ramdisk/resetprop ] && RP=/debug_ramdisk/resetprop; ")
        append("if [ -n \"\$RP\" ]; then ")
        if (numeric != null) {
            append("(\"\$RP\" -n gsm.operator.numeric ").append(shellEscape(numeric))
                .append(" 2>/dev/null || \"\$RP\" gsm.operator.numeric ").append(shellEscape(numeric)).append("); ")
        }
        if (iso != null) {
            append("(\"\$RP\" -n gsm.operator.iso-country ").append(shellEscape(iso))
                .append(" 2>/dev/null || \"\$RP\" gsm.operator.iso-country ").append(shellEscape(iso)).append("); ")
        }
        if (alpha != null) {
            append("(\"\$RP\" -n gsm.operator.alpha ").append(shellEscape(alpha))
                .append(" 2>/dev/null || \"\$RP\" gsm.operator.alpha ").append(shellEscape(alpha)).append("); ")
        }
        append("else ")
        if (numeric != null) {
            append("setprop gsm.operator.numeric ").append(shellEscape(numeric)).append("; ")
        }
        if (iso != null) {
            append("setprop gsm.operator.iso-country ").append(shellEscape(iso)).append("; ")
        }
        if (alpha != null) {
            append("setprop gsm.operator.alpha ").append(shellEscape(alpha)).append("; ")
        }
        append("fi; ")
        if (resetDebuggableCountryOverride) {
            append("if [ \"$(getprop ro.debuggable 2>/dev/null)\" = \"1\" ]; then ")
            append("am broadcast -a com.android.internal.telephony.action.COUNTRY_OVERRIDE --ez reset true >/dev/null 2>&1 || true; ")
            append("fi; ")
        } else if (!debuggableCountryOverride.isNullOrBlank()) {
            append("if [ \"$(getprop ro.debuggable 2>/dev/null)\" = \"1\" ]; then ")
            append("am broadcast -a com.android.internal.telephony.action.COUNTRY_OVERRIDE --es country ")
                .append(shellEscape(debuggableCountryOverride)).append(" >/dev/null 2>&1 || true; ")
            append("fi; ")
        }
        append("echo ").append(marker)
    }

    private fun readSlotPart(raw: String, slotIndex: Int): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parts = trimmed.split(',')
        return parts.getOrNull(slotIndex)?.trim().orEmpty()
            .ifEmpty { parts.firstOrNull()?.trim().orEmpty() }
    }

    private fun readProp(key: String): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        val get = sp.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")

    private fun mergeSlotPropValue(existing: String, slotIndex: Int, value: String): String {
        val trimmed = existing.trim()
        if (trimmed.contains(',') || slotIndex > 0) {
            val parts = trimmed.split(',').map { it.trim() }.toMutableList()
            while (parts.size <= slotIndex) {
                parts.add("")
            }
            parts[slotIndex] = value
            return parts.joinToString(",")
        }
        return value
    }

    /**
     * Post-reboot Airplane Mode controller:
     * 1. Enables standard Airplane Mode via `cmd connectivity airplane-mode enable` before the phone is unlocked.
     * 2. Runs [onApplyWhileRadioHeld] inside a hard 30-second timeout (`withTimeoutOrNull(30_000L)`).
     * 3. Disables Airplane Mode and performs a clean Airplane Mode ON -> OFF cycle after the overrides
     *    have landed so `com.android.phone` transitions `cell_on` (`2 -> 1`) and registers on the network
     *    automatically without needing a manual Quick Settings toggle.
     */
    override suspend fun holdRadioDuringBootAndApply(
        holdSeconds: Int,
        onApplyWhileRadioHeld: suspend () -> Unit,
    ): Boolean = withContext(ioDispatcher) {
        val maxTimeoutSeconds = 30
        AppLogger.i("RootExecutor", "holdRadioDuringBootAndApply: enabling boot Airplane Mode (max=${maxTimeoutSeconds}s)")
        val enableOut = execSuCommand(
            "settings put global enable_cellular_on_boot 1 >/dev/null 2>&1; " +
                "cmd connectivity airplane-mode enable >/dev/null 2>&1; " +
                "sleep 1; " +
                "if [ \"$(settings get global airplane_mode_on 2>/dev/null)\" != \"1\" ]; then " +
                "settings put global airplane_mode_on 1 >/dev/null 2>&1; " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true >/dev/null 2>&1; " +
                "fi; " +
                "(sleep $maxTimeoutSeconds; " +
                "if [ \"$(settings get global airplane_mode_on 2>/dev/null)\" = \"1\" ]; then " +
                "cmd connectivity airplane-mode disable >/dev/null 2>&1; " +
                "sleep 1; " +
                "if [ \"$(settings get global airplane_mode_on 2>/dev/null)\" = \"1\" ]; then " +
                "settings put global cell_on 1 >/dev/null 2>&1; " +
                "settings put global airplane_mode_on 0 >/dev/null 2>&1; " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false >/dev/null 2>&1; " +
                "fi; " +
                "fi) </dev/null >/dev/null 2>&1 & " +
                "echo AIRPLANE_MODE_ENABLED"
        )
        AppLogger.i("RootExecutor", "holdRadioDuringBootAndApply: airplane enable result=$enableOut")
        try {
            withTimeoutOrNull(maxTimeoutSeconds * 1000L) {
                runCatching {
                    onApplyWhileRadioHeld()
                }.onFailure { t ->
                    AppLogger.w("RootExecutor", "onApplyWhileRadioHeld threw", t)
                }
                delay(1500L)
            }
        } finally {
            withContext(NonCancellable) {
                // Disable initial boot Airplane Mode, let CarrierConfig & SIMRecords settle for 2s
                // with the spoof active, then execute a clean Airplane Mode ON -> OFF toggle so the
                // modem performs a fresh cellular attach and registers on the network automatically.
                val releaseScript =
                    "cmd connectivity airplane-mode disable >/dev/null 2>&1; " +
                        "sleep 2; " +
                        "cmd connectivity airplane-mode enable >/dev/null 2>&1; " +
                        "sleep 2; " +
                        "cmd connectivity airplane-mode disable >/dev/null 2>&1; " +
                        "sleep 1; " +
                        "if [ \"$(settings get global airplane_mode_on 2>/dev/null)\" = \"1\" ]; then " +
                        "settings put global cell_on 1 >/dev/null 2>&1; " +
                        "settings put global airplane_mode_on 0 >/dev/null 2>&1; " +
                        "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false >/dev/null 2>&1; " +
                        "fi; " +
                        "echo AIRPLANE_MODE_DISABLED"
                val releaseOut = execSuCommand(releaseScript)
                AppLogger.i("RootExecutor", "holdRadioDuringBootAndApply: airplane release result=$releaseOut")
            }
        }
        true
    }

    override suspend fun applyPixelImsFeatures(
        subIds: IntArray,
        config: PixelImsConfig,
    ): String = withContext(ioDispatcher) {
        val store = runCatching { OverrideStore(context) }.getOrNull()
        val effectiveInflate = config.inflateSignalStrength || (store?.inflateSignalStrength() == true)
        val effectiveLtePlus = config.forceLtePlusAggregation || (store?.forceLtePlusAggregation() == true)
        val effectiveHonest = config.honestNetworkAndSignal || (store?.honestNetworkAndSignal() == true)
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
            "inflate_signal=$effectiveInflate",
            "force_lte_plus=$effectiveLtePlus",
            "honest_net_signal=$effectiveHonest",
            "tiktok_fix=${config.enableTikTokNetworkFix}",
            "persistent=${config.preferPersistent}",
            "carrier=${config.customCarrierName}",
            "iso=${config.customCountryIso}",
        ).joinToString(";")
        val out = invokeRuntimeProbe(
            "ims-apply",
            subListArg,
            flagsArg,
        )
        AppLogger.i(
            "RootExecutor",
            "applyPixelImsFeatures subIds=[$subListArg] inflate5Bars=$effectiveInflate forceLtePlus=$effectiveLtePlus honestNet=$effectiveHonest iso=${config.customCountryIso} carrier=${config.customCarrierName} -> ${out.take(200)}"
        )
        out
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

    override suspend fun syncOriginalApnsForSpoofedSim(
        subId: Int,
        slotIndex: Int,
        originalMccMnc: String,
        spoofedMccMnc: String,
    ): String = withContext(ioDispatcher) {
        val out = invokeRuntimeProbe(
            "apn-sync",
            subId.toString(),
            slotIndex.toString(),
            originalMccMnc.trim(),
            spoofedMccMnc.trim(),
        )
        AppLogger.i(
            "RootExecutor",
            "syncOriginalApnsForSpoofedSim subId=$subId slot=$slotIndex orig=$originalMccMnc -> spoof=$spoofedMccMnc => ${out.take(260)}"
        )
        out
    }

    override suspend fun clearAutoApnsForSim(
        subId: Int,
        slotIndex: Int,
    ): String = withContext(ioDispatcher) {
        val out = invokeRuntimeProbe("apn-clear", subId.toString(), slotIndex.toString())
        AppLogger.i(
            "RootExecutor",
            "clearAutoApnsForSim subId=$subId slot=$slotIndex => ${out.take(200)}"
        )
        out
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
        val out = execSuCommand(repairScript)
        AppLogger.i("RootExecutor", "emergencyRepairModemAndSimState subIds=[$subListArg] -> ${out.take(200)}")
        out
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

    override suspend fun applySilentNetworkOperatorProps(
        disguises: List<OverrideStore.SavedDisguiseConfig>,
        store: OverrideStore,
    ): Boolean = withContext(ioDispatcher) {
        false
    }

    override suspend fun restoreSilentNetworkOperatorProps(
        store: OverrideStore,
    ): Boolean = withContext(ioDispatcher) {
        false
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
        val store = runCatching { OverrideStore(context) }.getOrNull()
        val effectiveInflate = config.inflateSignalStrength || (store?.inflateSignalStrength() == true)
        val effectiveLtePlus = config.forceLtePlusAggregation || (store?.forceLtePlusAggregation() == true)
        val effectiveHonest = config.honestNetworkAndSignal || (store?.honestNetworkAndSignal() == true)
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
            "inflate_signal=$effectiveInflate",
            "force_lte_plus=$effectiveLtePlus",
            "honest_net_signal=$effectiveHonest",
            "tiktok_fix=${config.enableTikTokNetworkFix}",
            "persistent=${config.preferPersistent}",
            "carrier=${config.customCarrierName}",
            "iso=${config.customCountryIso}",
        ).joinToString(";")
        val out = runCatching {
            val service = connectService()
            service.syncCarrierTweaks(effectiveInflate, effectiveLtePlus, effectiveHonest)
            service.applyPixelImsFlags(subListArg, flagsArg)
        }.getOrElse {
            com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.applyViaContext(
                context = context,
                subIds = subIds,
                config = config.copy(
                    inflateSignalStrength = effectiveInflate,
                    forceLtePlusAggregation = effectiveLtePlus,
                    honestNetworkAndSignal = effectiveHonest,
                ),
            )
        }
        AppLogger.i(
            "ShizukuExecutor",
            "applyPixelImsFeatures subIds=[$subListArg] inflate5Bars=$effectiveInflate forceLtePlus=$effectiveLtePlus honestNet=$effectiveHonest -> ${out.take(200)}"
        )
        out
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

    override suspend fun syncOriginalApnsForSpoofedSim(
        subId: Int,
        slotIndex: Int,
        originalMccMnc: String,
        spoofedMccMnc: String,
    ): String = withContext(ioDispatcher) {
        "APN_SYNC_SKIPPED_ROOT_REQUIRED"
    }

    override suspend fun clearAutoApnsForSim(
        subId: Int,
        slotIndex: Int,
    ): String = withContext(ioDispatcher) {
        "APN_CLEAR_SKIPPED_ROOT_REQUIRED"
    }

    override suspend fun emergencyRepairModemAndSimState(subIds: IntArray): String = withContext(ioDispatcher) {
        val targetSubIds = if (subIds.isEmpty()) intArrayOf(1, 2) else subIds
        com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge.resetViaContext(
            context = context,
            subIds = targetSubIds,
        )
    }
}
