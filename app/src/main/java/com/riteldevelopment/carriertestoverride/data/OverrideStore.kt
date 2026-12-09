package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.Locale

internal data class ApplyLayerState(
    val live: Boolean,
    val pending: Boolean,
)

/** Pure transition used by the persisted apply journal and its local regression tests. */
internal fun resolveApplyLayer(
    previous: ApplyLayerState,
    attempted: Boolean,
    succeeded: Boolean,
): ApplyLayerState = when {
    !attempted -> previous
    succeeded -> ApplyLayerState(live = true, pending = false)
    else -> ApplyLayerState(live = previous.live, pending = true)
}

/** Legacy recovery data cannot be attached to a newly observed card without user confirmation. */
internal fun isLegacyUnboundState(
    hasFingerprint: Boolean,
    fingerprintWasUnavailable: Boolean,
    hasSnapshot: Boolean,
    hasLiveOrPendingFlag: Boolean,
): Boolean = !hasFingerprint &&
    !fingerprintWasUnavailable &&
    (hasSnapshot || hasLiveOrPendingFlag)

/**
 * Per-subscription record of what this tool changed, plus all user preferences, Dual SIM profiles
 * (SIM 1 + SIM 2), custom operator names, and Pixel IMS settings.
 *
 * Uses [Context.createDeviceProtectedStorageContext] so that all settings are readable immediately
 * during `LOCKED_BOOT_COMPLETED` (Direct Boot) before the user unlocks the screen.
 */
class OverrideStore(context: Context) {

    private val storageContext: Context = runCatching {
        val appCtx = context.applicationContext ?: context
        if (appCtx.isDeviceProtectedStorage) {
            appCtx
        } else {
            appCtx.createDeviceProtectedStorageContext()?.also { dpCtx ->
                runCatching { dpCtx.moveSharedPreferencesFrom(appCtx, PREFS) }
            } ?: appCtx
        }
    }.getOrDefault(context)

    private val prefs: SharedPreferences =
        storageContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Snapshot of a subscription as it looked before this tool touched it. */
    data class Snapshot(
        val mccMnc: String?,
        val operatorName: String?,
        val countryIso: String?,
        val displayName: String?,
        /** The name source that went with [displayName], or [DISPLAY_NAME_SOURCE_NONE] if unknown. */
        val displayNameSource: Int,
    )

    /** Which layers this tool believes are currently applied to a subscription. */
    data class Flags(
        val simIdentity: Boolean,
        val appCountry: Boolean,
        val simPending: Boolean = false,
        val appCountryPending: Boolean = false,
    ) {
        val any: Boolean get() = simIdentity || appCountry
        val uncertain: Boolean get() = simPending || appCountryPending
    }

    fun snapshot(subId: Int): Snapshot = Snapshot(
        mccMnc = prefs.getString(originalNumericKey(subId), null),
        operatorName = prefs.getString(originalNameKey(subId), null),
        countryIso = prefs.getString(originalCountryKey(subId), null),
        displayName = prefs.getString(originalDisplayNameKey(subId), null),
        displayNameSource = prefs.getInt(originalDisplaySourceKey(subId), DISPLAY_NAME_SOURCE_NONE),
    )

    fun hasSimSnapshot(subId: Int): Boolean = prefs.contains(originalNumericKey(subId))

    fun hasCountrySnapshot(subId: Int): Boolean = prefs.contains(originalCountryKey(subId))

    fun hasDisplayNameSnapshot(subId: Int): Boolean =
        prefs.contains(originalDisplayNameKey(subId))

    /**
     * Records the SIM's real identity, but only the first time — a second call after an override is
     * already in place would immortalise the fake values as the "original" ones.
     */
    fun captureSimSnapshot(subId: Int, mccMnc: String, operatorName: String) {
        if (hasSimSnapshot(subId) || !mccMnc.matches(MCC_MNC)) return
        prefs.edit()
            .putString(originalNumericKey(subId), mccMnc)
            .putString(originalNameKey(subId), operatorName)
            .commitOrThrow("SIM identity snapshot")
    }

    /**
     * Records each hardware slot's original MCC/MNC independently (slot 0 vs slot 1) so Root APN
     * preservation always knows SIM 1's and SIM 2's real operators separately even if Android
     * reassigns a subscription ID across reboots.
     */
    fun captureSlotOriginalMccMnc(slotIndex: Int, mccMnc: String, overwriteIfDifferent: Boolean = false) {
        if (slotIndex < 0 || !mccMnc.matches(MCC_MNC)) return
        val key = slotOriginalNumericKey(slotIndex)
        if (!overwriteIfDifferent && prefs.contains(key)) return
        prefs.edit(commit = true) { putString(key, mccMnc) }
    }

    fun slotOriginalMccMnc(slotIndex: Int): String? {
        if (slotIndex < 0) return null
        return prefs.getString(slotOriginalNumericKey(slotIndex), null)
            ?.trim()
            ?.takeIf { it.matches(MCC_MNC) }
    }

    fun captureCountrySnapshot(subId: Int, countryIso: String) {
        if (hasCountrySnapshot(subId) || !countryIso.matches(ISO)) return
        prefs.edit()
            .putString(originalCountryKey(subId), countryIso.lowercase(Locale.ROOT))
            .commitOrThrow("country snapshot")
    }

    fun captureDisplayNameSnapshot(subId: Int, displayName: String?, source: Int) {
        if (hasDisplayNameSnapshot(subId) || displayName.isNullOrBlank()) return
        prefs.edit()
            .putString(originalDisplayNameKey(subId), displayName)
            .putInt(originalDisplaySourceKey(subId), source)
            .commitOrThrow("display-name snapshot")
    }

    fun flags(subId: Int): Flags {
        val simPending = prefs.getBoolean(simPendingKey(subId), false)
        val countryPending = prefs.getBoolean(countryPendingKey(subId), false)
        return Flags(
            simIdentity = prefs.getBoolean(simLayerKey(subId), false) ||
                prefs.getBoolean(legacyOverriddenKey(subId), false) || simPending,
            appCountry = prefs.getBoolean(countryLayerKey(subId), false) || countryPending,
            simPending = simPending,
            appCountryPending = countryPending,
        )
    }

    /** Synchronously journals the layers immediately before the first privileged write. */
    fun markApplyPending(subId: Int, simIdentity: Boolean, appCountry: Boolean) {
        prefs.edit().apply {
            if (simIdentity) putBoolean(simPendingKey(subId), true)
            if (appCountry) putBoolean(countryPendingKey(subId), true)
        }.commitOrThrow("pending apply journal")
    }

    /** Resolves only outcomes that are certain; a failed reply leaves that layer pending. */
    fun finishApply(
        subId: Int,
        simAttempted: Boolean,
        simSucceeded: Boolean,
        countryAttempted: Boolean,
        countrySucceeded: Boolean,
    ) {
        val sim = resolveApplyLayer(
            previous = ApplyLayerState(
                live = prefs.getBoolean(simLayerKey(subId), false) ||
                    prefs.getBoolean(legacyOverriddenKey(subId), false),
                pending = prefs.getBoolean(simPendingKey(subId), false),
            ),
            attempted = simAttempted,
            succeeded = simSucceeded,
        )
        val country = resolveApplyLayer(
            previous = ApplyLayerState(
                live = prefs.getBoolean(countryLayerKey(subId), false),
                pending = prefs.getBoolean(countryPendingKey(subId), false),
            ),
            attempted = countryAttempted,
            succeeded = countrySucceeded,
        )
        prefs.edit().apply {
            if (simAttempted) {
                putBoolean(simLayerKey(subId), sim.live)
                putBoolean(legacyOverriddenKey(subId), sim.live)
                if (sim.pending) putBoolean(simPendingKey(subId), true)
                else remove(simPendingKey(subId))
            }
            if (countryAttempted) {
                putBoolean(countryLayerKey(subId), country.live)
                if (country.pending) putBoolean(countryPendingKey(subId), true)
                else remove(countryPendingKey(subId))
            }
        }.commitOrThrow("apply result")
    }

    fun setFlags(subId: Int, simIdentity: Boolean? = null, appCountry: Boolean? = null) {
        val editor = prefs.edit()
        if (simIdentity != null) {
            editor.putBoolean(simLayerKey(subId), simIdentity)
                .putBoolean(legacyOverriddenKey(subId), simIdentity)
                .remove(simPendingKey(subId))
        }
        if (appCountry != null) {
            editor.putBoolean(countryLayerKey(subId), appCountry)
                .remove(countryPendingKey(subId))
        }
        editor.commitOrThrow("layer flags")
    }

    // ---------------------------------------------------------------- subscription identity

    fun hasFingerprint(subId: Int): Boolean = prefs.contains(fingerprintKey(subId))

    fun fingerprintWasUnavailable(subId: Int): Boolean =
        prefs.getBoolean(fingerprintUnavailableKey(subId), false)

    /** True for pre-fingerprint recovery state whose physical card can no longer be proven. */
    fun hasLegacyUnboundState(subId: Int): Boolean = isLegacyUnboundState(
        hasFingerprint = hasFingerprint(subId),
        fingerprintWasUnavailable = fingerprintWasUnavailable(subId),
        hasSnapshot = hasSimSnapshot(subId) ||
            hasCountrySnapshot(subId) ||
            hasDisplayNameSnapshot(subId),
        hasLiveOrPendingFlag = prefs.getBoolean(simLayerKey(subId), false) ||
            prefs.getBoolean(countryLayerKey(subId), false) ||
            prefs.getBoolean(legacyOverriddenKey(subId), false) ||
            prefs.getBoolean(simPendingKey(subId), false) ||
            prefs.getBoolean(countryPendingKey(subId), false),
    )

    /**
     * Automatically binds or marks fingerprint availability for any pre-existing unbound snapshot
     * so the user is never locked out with `error_sim_identity_unbound`.
     */
    fun reconcileUnboundState(subId: Int, fingerprint: String? = null) {
        if (!hasLegacyUnboundState(subId)) return
        if (!fingerprint.isNullOrBlank()) {
            prefs.edit()
                .putString(fingerprintKey(subId), fingerprint)
                .remove(fingerprintUnavailableKey(subId))
                .commitOrThrow("reconcile SIM fingerprint")
        } else {
            prefs.edit()
                .putBoolean(fingerprintUnavailableKey(subId), true)
                .commitOrThrow("reconcile unavailable SIM fingerprint marker")
        }
    }

    fun prepareForApply(subId: Int, fingerprint: String?): Boolean {
        if (hasLegacyUnboundState(subId)) {
            reconcileUnboundState(subId, fingerprint)
        }
        if (fingerprint.isNullOrBlank()) {
            markFingerprintUnavailable(subId)
            return false
        }
        val stored = prefs.getString(fingerprintKey(subId), null)
        if (stored == null) {
            prefs.edit().putString(fingerprintKey(subId), fingerprint)
                .remove(fingerprintUnavailableKey(subId))
                .commitOrThrow("SIM fingerprint")
            return false
        }
        if (stored == fingerprint) return false
        clearSubscriptionState(subId, replacementFingerprint = fingerprint)
        return true
    }

    fun markFingerprintUnavailable(subId: Int) {
        if (hasFingerprint(subId) || fingerprintWasUnavailable(subId)) return
        prefs.edit().putBoolean(fingerprintUnavailableKey(subId), true)
            .commitOrThrow("unavailable SIM fingerprint marker")
    }

    fun fingerprintMatches(subId: Int, fingerprint: String?): Boolean {
        if (hasLegacyUnboundState(subId)) {
            reconcileUnboundState(subId, fingerprint)
        }
        if (fingerprint.isNullOrBlank()) return true
        val stored = prefs.getString(fingerprintKey(subId), null)
        if (stored == null) {
            prefs.edit().putString(fingerprintKey(subId), fingerprint)
                .remove(fingerprintUnavailableKey(subId))
                .commitOrThrow("SIM fingerprint")
            return true
        }
        return stored == fingerprint
    }

    private fun clearSubscriptionState(subId: Int, replacementFingerprint: String? = null) {
        prefs.edit()
            .remove(originalNumericKey(subId))
            .remove(originalNameKey(subId))
            .remove(originalCountryKey(subId))
            .remove(originalDisplayNameKey(subId))
            .remove(originalDisplaySourceKey(subId))
            .remove(simLayerKey(subId))
            .remove(countryLayerKey(subId))
            .remove(legacyOverriddenKey(subId))
            .remove(simPendingKey(subId))
            .remove(countryPendingKey(subId))
            .remove(fingerprintUnavailableKey(subId))
            .apply {
                if (replacementFingerprint == null) remove(fingerprintKey(subId))
                else putString(fingerprintKey(subId), replacementFingerprint)
            }
            .commitOrThrow("subscription state")
    }

    private fun SharedPreferences.Editor.commitOrThrow(label: String) {
        if (!commit()) throw IllegalStateException("Could not persist $label")
    }

    // ---------------------------------------------------------------- choices & active editor state

    fun recentPresetIds(): List<String> = prefs.getString(RECENT_PRESETS, null)
        .orEmpty()
        .split(LIST_SEPARATOR)
        .filter { it.isNotBlank() }

    fun rememberPreset(id: String) {
        if (id.isBlank()) return
        val updated = (listOf(id) + recentPresetIds().filter { it != id }).take(MAX_RECENT_PRESETS)
        prefs.edit(commit = true) { putString(RECENT_PRESETS, updated.joinToString(LIST_SEPARATOR)) }
    }

    fun targetPackages(): List<String>? {
        if (!prefs.contains(TARGET_PACKAGES)) return null
        return prefs.getString(TARGET_PACKAGES, "")
            .orEmpty()
            .split(LIST_SEPARATOR)
            .filter { it.isNotBlank() }
    }

    fun setTargetPackages(packages: List<String>) {
        prefs.edit(commit = true) {
            putString(TARGET_PACKAGES, packages.filter { it.isNotBlank() }.joinToString(LIST_SEPARATOR))
        }
    }

    fun clearTargetPackages() {
        prefs.edit(commit = true) { remove(TARGET_PACKAGES) }
    }

    fun notificationPromptShown(): Boolean = prefs.getBoolean(NOTIFICATION_PROMPT_SHOWN, false)

    fun markNotificationPromptShown() {
        prefs.edit(commit = true) { putBoolean(NOTIFICATION_PROMPT_SHOWN, true) }
    }

    /** Persists the current editor fields (including custom carrier name) immediately as the user edits. */
    fun saveEditorState(
        presetId: String?,
        mccMnc: String,
        countryIso: String,
        carrierName: String,
        layers: LayerSelection,
    ) {
        prefs.edit(commit = true) {
            putBoolean(EDITOR_SAVED, true)
            if (presetId == null) remove(EDITOR_PRESET_ID) else putString(EDITOR_PRESET_ID, presetId)
            putString(EDITOR_MCC_MNC, mccMnc)
            putString(EDITOR_COUNTRY_ISO, countryIso)
            putString(EDITOR_CARRIER_NAME, carrierName)
            putBoolean(EDITOR_SIM_LAYER, layers.simIdentity)
            putBoolean(EDITOR_COUNTRY_LAYER, layers.appCountry)
            putBoolean(EDITOR_RENAME_LAYER, layers.carrierNameOverride)
        }
    }

    fun hasSavedEditorState(): Boolean = prefs.getBoolean(EDITOR_SAVED, false)

    fun editorPresetId(defaultId: String?): String? =
        if (!hasSavedEditorState()) defaultId else prefs.getString(EDITOR_PRESET_ID, null)

    fun editorMccMnc(defaultMccMnc: String): String =
        if (!hasSavedEditorState()) defaultMccMnc else prefs.getString(EDITOR_MCC_MNC, defaultMccMnc).orEmpty()

    fun editorCountryIso(defaultIso: String): String =
        if (!hasSavedEditorState()) defaultIso else prefs.getString(EDITOR_COUNTRY_ISO, defaultIso).orEmpty()

    fun editorCarrierName(defaultCarrierName: String): String =
        if (!hasSavedEditorState()) defaultCarrierName else prefs.getString(EDITOR_CARRIER_NAME, defaultCarrierName).orEmpty()

    fun editorLayers(): LayerSelection = LayerSelection(
        simIdentity = prefs.getBoolean(EDITOR_SIM_LAYER, true),
        appCountry = prefs.getBoolean(EDITOR_COUNTRY_LAYER, true),
        carrierNameOverride = prefs.getBoolean(EDITOR_RENAME_LAYER, true),
    )

    // ---------------------------------------------------------------- root, boot radio hold & pixel ims

    data class SavedDisguiseConfig(
        val subId: Int,
        val slotIndex: Int = 0,
        val mccMnc: String,
        val countryIso: String,
        val carrierName: String,
        val presetId: String? = null,
        val simIdentity: Boolean,
        val appCountry: Boolean,
        val carrierNameOverride: Boolean,
    )

    val privilegeMode: PrivilegeMode
        get() = privilegeMode()

    val autoRestoreOnBoot: Boolean
        get() = autoRestoreOnBoot()

    val bootRestoreDelaySeconds: Int
        get() = bootRestoreDelaySeconds()

    val autoRestartIntervalMinutes: Int
        get() = autoRestartIntervalMinutes()

    val bootRadioHoldEnabled: Boolean
        get() = bootRadioHoldEnabled()

    val spoofWatchdogEnabled: Boolean
        get() = spoofWatchdogEnabled()

    val preserveApnMode: Boolean
        get() = preserveApnMode()

    val spoofNetworkOperatorRoot: Boolean
        get() = spoofNetworkOperatorRoot()

    fun privilegeMode(): PrivilegeMode {
        val raw = prefs.getString(PRIVILEGE_MODE, PrivilegeMode.ROOT.name).orEmpty()
        return runCatching { PrivilegeMode.valueOf(raw) }.getOrDefault(PrivilegeMode.ROOT)
    }

    fun setPrivilegeMode(mode: PrivilegeMode) {
        prefs.edit(commit = true) { putString(PRIVILEGE_MODE, mode.name) }
    }

    fun autoRestoreOnBoot(): Boolean = prefs.getBoolean(AUTO_RESTORE_ON_BOOT, true)

    fun setAutoRestoreOnBoot(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(AUTO_RESTORE_ON_BOOT, enabled) }
    }

    fun bootRadioHoldEnabled(): Boolean = prefs.getBoolean(BOOT_RADIO_HOLD_ENABLED, true)

    fun setBootRadioHoldEnabled(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(BOOT_RADIO_HOLD_ENABLED, enabled) }
    }

    /**
     * Background watchdog that periodically verifies whether the SIM disguise is still active
     * and automatically re-applies it if cellular signal loss, SIM reload, or modem reset caused it to drop.
     */
    fun spoofWatchdogEnabled(): Boolean = prefs.getBoolean(SPOOF_WATCHDOG_ENABLED, true)

    fun setSpoofWatchdogEnabled(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(SPOOF_WATCHDOG_ENABLED, enabled) }
    }

    /**
     * Root-only APN preservation toggle: after full spoofing (and after boot/watchdog auto-restore),
     * reads each SIM's own original MCC/MNC independently (SIM 1 vs SIM 2) and clones its real
     * operator APNs (including IMS for VoLTE/VoWiFi) into `telephony.db` scoped by that SIM's ICCID
     * plus sets `preferapn` per `subId`.
     */
    fun preserveApnMode(): Boolean = prefs.getBoolean(PRESERVE_APN_MODE, false)

    fun setPreserveApnMode(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(PRESERVE_APN_MODE, enabled) }
    }

    /**
     * Experimental Root-only toggle: silently mirrors `gsm.operator.numeric`,
     * `gsm.operator.iso-country`, and `gsm.operator.alpha` via `resetprop -n` to match
     * the active SIM disguise without touching RIL, APN, CarrierConfig, or IMS so
     * LTE, 5G, VoLTE, and VoWiFi remain uninterrupted.
     */
    fun spoofNetworkOperatorRoot(): Boolean =
        prefs.getBoolean(EXPERIMENTAL_SPOOF_NETWORK_OPERATOR_ROOT, false)

    fun setSpoofNetworkOperatorRoot(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(EXPERIMENTAL_SPOOF_NETWORK_OPERATOR_ROOT, enabled) }
    }

    /**
     * Sub-toggle under Honest Network Indicator: remaps legacy status-bar RAT icons via the
     * built-in LSPosed hook in `com.android.systemui` (`G -> 2G`, `E -> 2G+`, `3G/H -> 3G`,
     * `H+ -> 3G+`).
     */
    fun customRatIconsEnabled(): Boolean =
        prefs.getBoolean(CUSTOM_RAT_ICONS_LSPOSED, false)

    fun setCustomRatIconsEnabled(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(CUSTOM_RAT_ICONS_LSPOSED, enabled) }
    }

    fun captureOriginalNetworkOperatorProps(numeric: String, iso: String, alpha: String) {
        val cleanNum = numeric.trim()
        val cleanIso = iso.trim()
        val cleanAlpha = alpha.trim()
        if (cleanNum.isEmpty() && cleanIso.isEmpty() && cleanAlpha.isEmpty()) return
        prefs.edit(commit = true) {
            if (cleanNum.isNotEmpty() && prefs.getString(ORIG_NET_OPERATOR_NUMERIC, null).isNullOrBlank()) {
                putString(ORIG_NET_OPERATOR_NUMERIC, cleanNum)
            }
            if (cleanIso.isNotEmpty() && prefs.getString(ORIG_NET_OPERATOR_ISO, null).isNullOrBlank()) {
                putString(ORIG_NET_OPERATOR_ISO, cleanIso)
            }
            if (cleanAlpha.isNotEmpty() && prefs.getString(ORIG_NET_OPERATOR_ALPHA, null).isNullOrBlank()) {
                putString(ORIG_NET_OPERATOR_ALPHA, cleanAlpha)
            }
        }
    }

    fun originalNetworkOperatorProps(): Triple<String, String, String> = Triple(
        prefs.getString(ORIG_NET_OPERATOR_NUMERIC, "").orEmpty().trim(),
        prefs.getString(ORIG_NET_OPERATOR_ISO, "").orEmpty().trim(),
        prefs.getString(ORIG_NET_OPERATOR_ALPHA, "").orEmpty().trim(),
    )

    fun clearOriginalNetworkOperatorProps() {
        prefs.edit(commit = true) {
            remove(ORIG_NET_OPERATOR_NUMERIC)
            remove(ORIG_NET_OPERATOR_ISO)
            remove(ORIG_NET_OPERATOR_ALPHA)
        }
    }

    /** Optional user-specified GitHub `owner/repo` for checking Releases if auto-detection is empty or overridden. */
    fun customUpdateGithubRepo(): String =
        prefs.getString(CUSTOM_UPDATE_GITHUB_REPO, "").orEmpty().trim()

    fun setCustomUpdateGithubRepo(repoSlug: String) {
        val clean = repoSlug.trim()
        prefs.edit(commit = true) {
            if (clean.isEmpty()) remove(CUSTOM_UPDATE_GITHUB_REPO)
            else putString(CUSTOM_UPDATE_GITHUB_REPO, clean)
        }
    }

    /** Delay in seconds after boot before spoofing is automatically restored (default 15s). */
    fun bootRestoreDelaySeconds(): Int =
        prefs.getInt(BOOT_RESTORE_DELAY_SECONDS, DEFAULT_BOOT_DELAY_SECONDS).coerceIn(0, 600)

    fun setBootRestoreDelaySeconds(seconds: Int) {
        prefs.edit(commit = true) { putInt(BOOT_RESTORE_DELAY_SECONDS, seconds.coerceIn(0, 600)) }
    }

    /** Time in minutes after which spoofing automatically restarts/re-applies (0 = off). */
    fun autoRestartIntervalMinutes(): Int =
        prefs.getInt(AUTO_RESTART_INTERVAL_MINUTES, 0).coerceIn(0, 1440)

    fun setAutoRestartIntervalMinutes(minutes: Int) {
        prefs.edit(commit = true) { putInt(AUTO_RESTART_INTERVAL_MINUTES, minutes.coerceIn(0, 1440)) }
    }

    fun isOverrideActive(): Boolean =
        prefs.getBoolean(IS_OVERRIDE_ACTIVE, false) || loadAllActiveDisguises().isNotEmpty()

    fun setOverrideActive(active: Boolean, timestampMillis: Long = System.currentTimeMillis()) {
        prefs.edit(commit = true) {
            putBoolean(IS_OVERRIDE_ACTIVE, active)
            if (active && timestampMillis > 0L) {
                putLong(LAST_APPLIED_TIMESTAMP_MS, timestampMillis)
            }
        }
    }

    fun isImsActive(): Boolean = prefs.getBoolean(IS_IMS_ACTIVE, false)

    fun setImsActive(active: Boolean, timestampMillis: Long = System.currentTimeMillis()) {
        prefs.edit(commit = true) {
            putBoolean(IS_IMS_ACTIVE, active)
            if (active && timestampMillis > 0L) {
                putLong(LAST_APPLIED_TIMESTAMP_MS, timestampMillis)
            }
        }
    }

    fun isRootGrantedOnce(): Boolean = prefs.getBoolean(ROOT_GRANTED_ONCE, false)

    fun setRootGrantedOnce(granted: Boolean) {
        prefs.edit(commit = true) { putBoolean(ROOT_GRANTED_ONCE, granted) }
    }

    /**
     * Checks if Samsung One UI is running (`SemFloatingFeature` or `ro.build.version.oneui`) and,
     * if so, forces both AOSP CarrierConfig switches to `false` in SharedPreferences.
     */
    fun enforceOneUiLockIfNeeded(): Boolean {
        val isOneUi = FirmwareProfile.isSamsungOneUi()
        if (isOneUi) {
            if (
                prefs.getBoolean(AOSP_INFLATE_SIGNAL_STRENGTH, false) ||
                prefs.getBoolean(AOSP_FORCE_LTE_PLUS_AGGREGATION, false)
            ) {
                prefs.edit(commit = true) {
                    putBoolean(AOSP_INFLATE_SIGNAL_STRENGTH, false)
                    putBoolean(AOSP_FORCE_LTE_PLUS_AGGREGATION, false)
                }
            }
        }
        return isOneUi
    }

    fun inflateSignalStrength(): Boolean {
        if (FirmwareProfile.isSamsungOneUi()) return false
        return prefs.getBoolean(AOSP_INFLATE_SIGNAL_STRENGTH, false)
    }

    fun setInflateSignalStrength(enabled: Boolean) {
        val effective = if (FirmwareProfile.isSamsungOneUi()) false else enabled
        prefs.edit(commit = true) { putBoolean(AOSP_INFLATE_SIGNAL_STRENGTH, effective) }
    }

    fun forceLtePlusAggregation(): Boolean {
        if (FirmwareProfile.isSamsungOneUi()) return false
        return prefs.getBoolean(AOSP_FORCE_LTE_PLUS_AGGREGATION, false)
    }

    fun setForceLtePlusAggregation(enabled: Boolean) {
        val effective = if (FirmwareProfile.isSamsungOneUi()) false else enabled
        prefs.edit(commit = true) { putBoolean(AOSP_FORCE_LTE_PLUS_AGGREGATION, effective) }
    }

    fun honestNetworkAndSignal(): Boolean =
        prefs.getBoolean(HONEST_NETWORK_AND_SIGNAL, false)

    fun setHonestNetworkAndSignal(enabled: Boolean) {
        prefs.edit(commit = true) { putBoolean(HONEST_NETWORK_AND_SIGNAL, enabled) }
    }

    fun hasAnyAospCarrierTweakEnabled(): Boolean =
        honestNetworkAndSignal() ||
            (!FirmwareProfile.isSamsungOneUi() && (inflateSignalStrength() || forceLtePlusAggregation()))

    fun lastAppliedTimestampMillis(): Long = prefs.getLong(LAST_APPLIED_TIMESTAMP_MS, 0L)

    /**
     * Saves a disguise profile for one SIM slot (0 or 1) and also updates the primary saved keys.
     * Preserves custom operatorName (`carrierName`), `mccMnc`, `countryIso`, `presetId`, and layer flags.
     */
    fun saveDisguiseConfig(config: SavedDisguiseConfig) {
        val slot = config.slotIndex.coerceIn(0, 1)
        prefs.edit(commit = true) {
            putBoolean(IS_OVERRIDE_ACTIVE, true)
            putLong(LAST_APPLIED_TIMESTAMP_MS, System.currentTimeMillis())
            putInt(SAVED_DISGUISE_SUB_ID, config.subId)
            putInt(SAVED_DISGUISE_SLOT_INDEX, slot)
            putString(SAVED_DISGUISE_MCC_MNC, config.mccMnc)
            putString(SAVED_DISGUISE_ISO, config.countryIso)
            putString(SAVED_DISGUISE_CARRIER, config.carrierName)
            if (config.presetId == null) remove(SAVED_DISGUISE_PRESET_ID)
            else putString(SAVED_DISGUISE_PRESET_ID, config.presetId)
            putBoolean(SAVED_DISGUISE_SIM_LAYER, config.simIdentity)
            putBoolean(SAVED_DISGUISE_COUNTRY_LAYER, config.appCountry)
            putBoolean(SAVED_DISGUISE_RENAME, config.carrierNameOverride)

            // Also store per-slot so SIM 1 and SIM 2 profiles coexist without overwriting each other
            putBoolean(slotActiveKey(slot), true)
            putInt(slotSubIdKey(slot), config.subId)
            putString(slotMccMncKey(slot), config.mccMnc)
            putString(slotIsoKey(slot), config.countryIso)
            putString(slotCarrierKey(slot), config.carrierName)
            if (config.presetId == null) remove(slotPresetIdKey(slot))
            else putString(slotPresetIdKey(slot), config.presetId)
            putBoolean(slotSimLayerKey(slot), config.simIdentity)
            putBoolean(slotCountryLayerKey(slot), config.appCountry)
            putBoolean(slotRenameKey(slot), config.carrierNameOverride)
        }
    }

    /**
     * Atomically saves identical or per-SIM disguise configurations for both SIM 1 and SIM 2.
     */
    fun saveDisguiseConfigsForBothSims(configs: List<SavedDisguiseConfig>) {
        configs.forEach { saveDisguiseConfig(it) }
    }

    fun savedDisguiseForSlotOrSub(slotIndex: Int, subId: Int): SavedDisguiseConfig? {
        val all = loadAllActiveDisguises()
        return all.firstOrNull { it.subId == subId }
            ?: all.firstOrNull { it.slotIndex == slotIndex }
    }

    fun clearSavedDisguiseForSubId(subId: Int) {
        prefs.edit(commit = true) {
            for (slot in 0..1) {
                if (prefs.getInt(slotSubIdKey(slot), -1) == subId) {
                    putBoolean(slotActiveKey(slot), false)
                    remove(slotSubIdKey(slot))
                }
            }
            if (prefs.getInt(SAVED_DISGUISE_SUB_ID, -1) == subId) {
                remove(SAVED_DISGUISE_SUB_ID)
                remove(SAVED_DISGUISE_SLOT_INDEX)
                remove(SAVED_DISGUISE_MCC_MNC)
                remove(SAVED_DISGUISE_ISO)
                remove(SAVED_DISGUISE_CARRIER)
                remove(SAVED_DISGUISE_PRESET_ID)
                remove(SAVED_DISGUISE_SIM_LAYER)
                remove(SAVED_DISGUISE_COUNTRY_LAYER)
                remove(SAVED_DISGUISE_RENAME)
            }
            val anySlotStillActive = (0..1).any { prefs.getBoolean(slotActiveKey(it), false) }
            if (!anySlotStillActive) {
                putBoolean(IS_OVERRIDE_ACTIVE, false)
            }
        }
    }

    fun clearSavedDisguiseConfig() {
        prefs.edit(commit = true) {
            putBoolean(IS_OVERRIDE_ACTIVE, false)
            for (slot in 0..1) {
                putBoolean(slotActiveKey(slot), false)
                remove(slotSubIdKey(slot))
                remove(slotMccMncKey(slot))
                remove(slotIsoKey(slot))
                remove(slotCarrierKey(slot))
                remove(slotPresetIdKey(slot))
                remove(slotSimLayerKey(slot))
                remove(slotCountryLayerKey(slot))
                remove(slotRenameKey(slot))
            }
            remove(SAVED_DISGUISE_SUB_ID)
            remove(SAVED_DISGUISE_SLOT_INDEX)
            remove(SAVED_DISGUISE_MCC_MNC)
            remove(SAVED_DISGUISE_ISO)
            remove(SAVED_DISGUISE_CARRIER)
            remove(SAVED_DISGUISE_PRESET_ID)
            remove(SAVED_DISGUISE_SIM_LAYER)
            remove(SAVED_DISGUISE_COUNTRY_LAYER)
            remove(SAVED_DISGUISE_RENAME)
        }
    }

    /**
     * Loads all active saved SIM disguise profiles (both SIM 1 and SIM 2 when both are active).
     */
    fun loadAllActiveDisguises(): List<SavedDisguiseConfig> {
        val list = mutableListOf<SavedDisguiseConfig>()
        for (slot in 0..1) {
            if (!prefs.getBoolean(slotActiveKey(slot), false)) continue
            val subId = prefs.getInt(slotSubIdKey(slot), -1)
            if (subId < 0) continue
            val mccMnc = prefs.getString(slotMccMncKey(slot), "").orEmpty()
            val countryIso = prefs.getString(slotIsoKey(slot), "").orEmpty()
            val carrierName = prefs.getString(slotCarrierKey(slot), "").orEmpty()
            if (mccMnc.isBlank() && countryIso.isBlank()) continue
            list.add(
                SavedDisguiseConfig(
                    subId = subId,
                    slotIndex = slot,
                    mccMnc = mccMnc,
                    countryIso = countryIso,
                    carrierName = carrierName,
                    presetId = prefs.getString(slotPresetIdKey(slot), null),
                    simIdentity = prefs.getBoolean(slotSimLayerKey(slot), true),
                    appCountry = prefs.getBoolean(slotCountryLayerKey(slot), true),
                    carrierNameOverride = prefs.getBoolean(slotRenameKey(slot), true),
                )
            )
        }
        if (list.isEmpty()) {
            savedDisguiseConfig()?.let { list.add(it) }
        }
        return list.distinctBy { it.subId }
    }

    fun loadActiveDisguise(): SavedDisguiseConfig? =
        loadAllActiveDisguises().firstOrNull() ?: savedDisguiseConfig()

    fun savedDisguiseConfig(): SavedDisguiseConfig? {
        if (!prefs.contains(SAVED_DISGUISE_SUB_ID)) return null
        val subId = prefs.getInt(SAVED_DISGUISE_SUB_ID, -1)
        if (subId < 0) return null
        return SavedDisguiseConfig(
            subId = subId,
            slotIndex = prefs.getInt(SAVED_DISGUISE_SLOT_INDEX, 0),
            mccMnc = prefs.getString(SAVED_DISGUISE_MCC_MNC, "").orEmpty(),
            countryIso = prefs.getString(SAVED_DISGUISE_ISO, "").orEmpty(),
            carrierName = prefs.getString(SAVED_DISGUISE_CARRIER, "").orEmpty(),
            presetId = prefs.getString(SAVED_DISGUISE_PRESET_ID, null),
            simIdentity = prefs.getBoolean(SAVED_DISGUISE_SIM_LAYER, true),
            appCountry = prefs.getBoolean(SAVED_DISGUISE_COUNTRY_LAYER, true),
            carrierNameOverride = prefs.getBoolean(SAVED_DISGUISE_RENAME, true),
        )
    }

    fun savePixelImsConfig(config: PixelImsConfig) {
        prefs.edit(commit = true) {
            putBoolean(IMS_CONFIG_SAVED, true)
            putBoolean(IMS_SYNC_BOTH_SIMS, config.syncBothSims)
            putBoolean(IMS_VOLTE, config.enableVoLTE)
            putBoolean(IMS_VOWIFI, config.enableVoWiFi)
            putBoolean(IMS_VT, config.enableVT)
            putBoolean(IMS_VONR, config.enableVoNR)
            putBoolean(IMS_CROSS_SIM, config.enableCrossSIM)
            putBoolean(IMS_UT, config.enableUT)
            putBoolean(IMS_5G_NR, config.enable5GNR)
            putBoolean(IMS_5G_THRESH, config.enable5GThreshold)
            putBoolean(IMS_5G_PLUS_ICON, config.enable5GPlusIcon)
            putBoolean(IMS_SHOW_4G, config.enableShow4GForLTE)
            putBoolean(IMS_TIKTOK_FIX, config.enableTikTokNetworkFix)
            putString(IMS_CUSTOM_CARRIER, config.customCarrierName)
            putString(IMS_CUSTOM_ISO, config.customCountryIso)
            putBoolean(IMS_PERSISTENT, config.preferPersistent)
        }
    }

    fun loadPixelImsConfig(): PixelImsConfig? {
        if (!prefs.getBoolean(IMS_CONFIG_SAVED, false)) return null
        return PixelImsConfig(
            syncBothSims = prefs.getBoolean(IMS_SYNC_BOTH_SIMS, true),
            enableVoLTE = prefs.getBoolean(IMS_VOLTE, true),
            enableVoWiFi = prefs.getBoolean(IMS_VOWIFI, true),
            enableVT = prefs.getBoolean(IMS_VT, true),
            enableVoNR = prefs.getBoolean(IMS_VONR, true),
            enableCrossSIM = prefs.getBoolean(IMS_CROSS_SIM, true),
            enableUT = prefs.getBoolean(IMS_UT, true),
            enable5GNR = prefs.getBoolean(IMS_5G_NR, true),
            enable5GThreshold = prefs.getBoolean(IMS_5G_THRESH, true),
            enable5GPlusIcon = prefs.getBoolean(IMS_5G_PLUS_ICON, true),
            enableShow4GForLTE = prefs.getBoolean(IMS_SHOW_4G, false),
            inflateSignalStrength = inflateSignalStrength(),
            forceLtePlusAggregation = forceLtePlusAggregation(),
            honestNetworkAndSignal = honestNetworkAndSignal(),
            enableTikTokNetworkFix = prefs.getBoolean(IMS_TIKTOK_FIX, false),
            customCarrierName = prefs.getString(IMS_CUSTOM_CARRIER, "").orEmpty(),
            customCountryIso = prefs.getString(IMS_CUSTOM_ISO, "").orEmpty(),
            preferPersistent = prefs.getBoolean(IMS_PERSISTENT, false),
        )
    }

    companion object {
        const val DISPLAY_NAME_SOURCE_NONE = -1
        const val DEFAULT_BOOT_DELAY_SECONDS = 15

        private const val PREFS = "carrier_override_state"

        /** Safe in both lists: package names and preset ids are `[A-Za-z0-9_.@]` and never contain it. */
        private const val LIST_SEPARATOR = ","
        private const val RECENT_PRESETS = "recent_presets"
        private const val TARGET_PACKAGES = "target_packages"
        private const val NOTIFICATION_PROMPT_SHOWN = "notification_prompt_shown"
        private const val PRIVILEGE_MODE = "privilege_mode"
        private const val AUTO_RESTORE_ON_BOOT = "auto_restore_on_boot"
        private const val BOOT_RADIO_HOLD_ENABLED = "boot_radio_hold_enabled"
        private const val SPOOF_WATCHDOG_ENABLED = "spoof_watchdog_enabled"
        private const val PRESERVE_APN_MODE = "preserve_apn_mode_bool"
        private const val EXPERIMENTAL_SPOOF_NETWORK_OPERATOR_ROOT = "experimental_spoof_network_operator_root_bool"
        private const val ORIG_NET_OPERATOR_NUMERIC = "orig_net_operator_numeric"
        private const val ORIG_NET_OPERATOR_ISO = "orig_net_operator_iso"
        private const val ORIG_NET_OPERATOR_ALPHA = "orig_net_operator_alpha"
        private const val CUSTOM_UPDATE_GITHUB_REPO = "custom_update_github_repo"
        private const val BOOT_RESTORE_DELAY_SECONDS = "boot_restore_delay_seconds"
        private const val AUTO_RESTART_INTERVAL_MINUTES = "auto_restart_interval_minutes"

        private const val IS_OVERRIDE_ACTIVE = "is_override_active"
        private const val IS_IMS_ACTIVE = "is_ims_active"
        private const val ROOT_GRANTED_ONCE = "root_granted_once"
        private const val LAST_APPLIED_TIMESTAMP_MS = "last_applied_timestamp_ms"
        private const val AOSP_INFLATE_SIGNAL_STRENGTH = "aosp_inflate_signal_strength_bool"
        private const val AOSP_FORCE_LTE_PLUS_AGGREGATION = "aosp_force_lte_plus_aggregation"
        private const val HONEST_NETWORK_AND_SIGNAL = "honest_network_and_signal_bool"
        private const val CUSTOM_RAT_ICONS_LSPOSED = "custom_rat_icons_lsposed_bool"

        private const val EDITOR_SAVED = "editor_saved"
        private const val EDITOR_PRESET_ID = "editor_preset_id"
        private const val EDITOR_MCC_MNC = "editor_mcc_mnc"
        private const val EDITOR_COUNTRY_ISO = "editor_country_iso"
        private const val EDITOR_CARRIER_NAME = "editor_carrier_name"
        private const val EDITOR_SIM_LAYER = "editor_sim_layer"
        private const val EDITOR_COUNTRY_LAYER = "editor_country_layer"
        private const val EDITOR_RENAME_LAYER = "editor_rename_layer"

        private const val SAVED_DISGUISE_SUB_ID = "saved_disguise_sub_id"
        private const val SAVED_DISGUISE_SLOT_INDEX = "saved_disguise_slot_index"
        private const val SAVED_DISGUISE_MCC_MNC = "saved_disguise_mcc_mnc"
        private const val SAVED_DISGUISE_ISO = "saved_disguise_iso"
        private const val SAVED_DISGUISE_CARRIER = "saved_disguise_carrier"
        private const val SAVED_DISGUISE_PRESET_ID = "saved_disguise_preset_id"
        private const val SAVED_DISGUISE_SIM_LAYER = "saved_disguise_sim_layer"
        private const val SAVED_DISGUISE_COUNTRY_LAYER = "saved_disguise_country_layer"
        private const val SAVED_DISGUISE_RENAME = "saved_disguise_rename"

        private const val IMS_CONFIG_SAVED = "ims_config_saved"
        private const val IMS_SYNC_BOTH_SIMS = "ims_sync_both_sims"
        private const val IMS_VOLTE = "ims_volte"
        private const val IMS_VOWIFI = "ims_vowifi"
        private const val IMS_VT = "ims_vt"
        private const val IMS_VONR = "ims_vonr"
        private const val IMS_CROSS_SIM = "ims_cross_sim"
        private const val IMS_UT = "ims_ut"
        private const val IMS_5G_NR = "ims_5g_nr"
        private const val IMS_5G_THRESH = "ims_5g_thresh"
        private const val IMS_5G_PLUS_ICON = "ims_5g_plus_icon"
        private const val IMS_SHOW_4G = "ims_show_4g"
        private const val IMS_TIKTOK_FIX = "ims_tiktok_fix"
        private const val IMS_CUSTOM_CARRIER = "ims_custom_carrier"
        private const val IMS_CUSTOM_ISO = "ims_custom_iso"
        private const val IMS_PERSISTENT = "ims_persistent"
        private const val MAX_RECENT_PRESETS = 6

        private val MCC_MNC = Regex("[0-9]{5,6}")
        private val ISO = Regex("[A-Za-z]{2}")

        private fun slotActiveKey(slot: Int) = "saved_disguise_slot_${slot}_active"
        private fun slotSubIdKey(slot: Int) = "saved_disguise_slot_${slot}_sub_id"
        private fun slotMccMncKey(slot: Int) = "saved_disguise_slot_${slot}_mcc_mnc"
        private fun slotIsoKey(slot: Int) = "saved_disguise_slot_${slot}_iso"
        private fun slotCarrierKey(slot: Int) = "saved_disguise_slot_${slot}_carrier"
        private fun slotPresetIdKey(slot: Int) = "saved_disguise_slot_${slot}_preset_id"
        private fun slotSimLayerKey(slot: Int) = "saved_disguise_slot_${slot}_sim_layer"
        private fun slotCountryLayerKey(slot: Int) = "saved_disguise_slot_${slot}_country_layer"
        private fun slotRenameKey(slot: Int) = "saved_disguise_slot_${slot}_rename"

        private fun originalNumericKey(subId: Int) = "original_numeric_$subId"
        private fun slotOriginalNumericKey(slotIndex: Int) = "slot_original_numeric_$slotIndex"
        private fun originalNameKey(subId: Int) = "original_name_$subId"
        private fun originalCountryKey(subId: Int) = "original_country_$subId"
        private fun originalDisplayNameKey(subId: Int) = "original_display_name_$subId"
        private fun originalDisplaySourceKey(subId: Int) = "original_display_source_$subId"
        private fun simLayerKey(subId: Int) = "sim_layer_applied_$subId"
        private fun countryLayerKey(subId: Int) = "country_layer_applied_$subId"
        private fun legacyOverriddenKey(subId: Int) = "overridden_$subId"
        private fun simPendingKey(subId: Int) = "sim_layer_pending_$subId"
        private fun countryPendingKey(subId: Int) = "country_layer_pending_$subId"
        private fun fingerprintKey(subId: Int) = "sim_fingerprint_$subId"
        private fun fingerprintUnavailableKey(subId: Int) = "sim_fingerprint_unavailable_$subId"
    }
}
