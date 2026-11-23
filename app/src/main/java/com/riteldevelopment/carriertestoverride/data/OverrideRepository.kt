package com.riteldevelopment.carriertestoverride.data

import com.riteldevelopment.carriertestoverride.AppLogger
import com.riteldevelopment.carriertestoverride.CarrierConfigBridge
import com.riteldevelopment.carriertestoverride.CarrierOverrideUserService
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Locale

/** The region the user is asking the two layers to report. */
data class RegionTarget(
    val mccMnc: String,
    val countryIso: String,
    val carrierName: String,
) {
    /**
     * A syntactically valid test IMSI derived from the target network, padded to 15 digits. The
     * subscriber part is deliberately constant — nothing reads it except the SIM identity layer's own
     * plausibility check.
     */
    val testImsi: String
        get() = buildString {
            append(mccMnc)
            while (length < 14) append('0')
            append('1')
        }
}

/** Which of the two layers an operation should touch. */
data class LayerSelection(
    val simIdentity: Boolean,
    val appCountry: Boolean,
    val carrierNameOverride: Boolean,
) {
    val none: Boolean get() = !simIdentity && !appCountry
}

/** Stored live or pending state determines whether the real Network identity was restored. */
internal fun networkMayBeLive(flags: OverrideStore.Flags): Boolean =
    flags.simIdentity || flags.simPending

/** What kind of privileged operation ran, used only for wording progress and results. */
enum class OperationKind { APPLY, RESTORE, CLEAR_ALL, REFRESH_APPS }

/**
 * The outcome of one privileged operation.
 *
 * [simLayerFailed] and [countryLayerFailed] are recovered by matching the report the Java UserService
 * produces. That is a string contract rather than a typed one, but not a fragile one: the markers are
 * the very constants the service writes, so the two sides cannot drift apart silently. Making it typed
 * would mean revising the AIDL surface, which costs a re-validation of the privileged path on real
 * hardware and buys nothing the compiler is not already checking.
 */
data class OperationOutcome(
    val kind: OperationKind,
    val subId: Int,
    val message: String,
    /** The runtime capability dump, or null for operations whose success does not depend on one. */
    val probe: String?,
    val isError: Boolean,
    val simLayerFailed: Boolean,
    val countryLayerFailed: Boolean,
    /**
     * The apply landed and IMS was observed unregistered during the post-apply window.
     *
     * Not a failure — every layer the user asked for is in place — but the single most consequential
     * thing the operation can report, so it is lifted out of the detail text and into the headline
     * rather than left for whoever expands the report.
     */
    val imsUnregistered: Boolean = false,
    /** The overrides were removed, but automatic IMS recovery was skipped, unavailable or unconfirmed. */
    val imsRecoveryUnconfirmed: Boolean = false,
) {
    /**
     * Whether the privileged service ran far enough to report on the layers at all.
     *
     * Layer flags may only be reconciled when this is true. A failure *before* the service runs — a
     * dead binder, a refused bind, an exception on the way in — carries no per-layer marker, and
     * "no failure marker" must not be read as "that layer succeeded". Read that way, a restore that
     * never happened clears the flags and the tool forgets a live override is still on the SIM.
     */
    val reportedLayers: Boolean
        get() = !isError || simLayerFailed || countryLayerFailed
}

/**
 * Runs the privileged operations end to end: hold up the instrumented process, wait for Shizuku, get
 * permission, bind the shell-identity service, call it, then reconcile the local layer flags.
 */
class OverrideRepository(
    private val shizuku: ShizukuController,
    private val host: InstrumentationHost,
    private val store: OverrideStore,
    private val root: RootController? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Reported as the operation walks through its preconditions, so the UI can narrate the wait. */
    enum class Stage { HOST, SHIZUKU, PERMISSION, BINDING, RUNNING }

    suspend fun apply(
        sim: SimInfo,
        target: RegionTarget,
        layers: LayerSelection,
        onStage: (Stage) -> Unit,
        presetId: String? = null,
    ): OperationOutcome {
        val service = connect(onStage)
        return applyWithService(service, sim, target, layers, presetId, onStage)
    }

    suspend fun applyBothSims(
        sims: List<SimInfo>,
        target: RegionTarget,
        layers: LayerSelection,
        presetId: String?,
        onStage: (Stage) -> Unit,
    ): OperationOutcome {
        val service = connect(onStage)
        if (sims.size >= 2 && layers.simIdentity) {
            withContext(io) {
                for (sim in sims) {
                    runCatching {
                        service.applySimIdentityFast(
                            sim.subId,
                            target.mccMnc,
                            target.testImsi,
                            target.carrierName,
                        )
                    }
                }
            }
        }
        val outcomes = mutableListOf<OperationOutcome>()
        for (sim in sims) {
            outcomes += applyWithService(service, sim, target, layers, presetId, onStage)
        }
        val combinedMessage = outcomes.mapIndexed { idx, out ->
            "=== SIM ${idx + 1} (subId=${out.subId}) ===\n${out.message}"
        }.joinToString("\n\n")
        return OperationOutcome(
            kind = OperationKind.APPLY,
            subId = sims.firstOrNull()?.subId ?: -1,
            message = combinedMessage,
            probe = outcomes.firstOrNull()?.probe,
            isError = outcomes.any { it.isError },
            simLayerFailed = outcomes.any { it.simLayerFailed },
            countryLayerFailed = outcomes.any { it.countryLayerFailed },
            imsUnregistered = outcomes.any { it.imsUnregistered },
            imsRecoveryUnconfirmed = outcomes.any { it.imsRecoveryUnconfirmed },
        )
    }

    /**
     * Experimental APN-safe spoofing for one SIM: writes ONLY the CarrierConfig country/name/tweaks
     * overlay without calling `ITelephony.setCarrierTestOverride` or `refreshUiccProfile` on `IccRecords`,
     * leaving the operator's APNs, VoLTE, VoWiFi, and IMS profile untouched. (Caller applies slot-aware
     * `resetprop gsm.sim.operator.*` in Root mode right after.)
     */
    suspend fun applyPreserveApn(
        sim: SimInfo,
        target: RegionTarget,
        layers: LayerSelection,
        onStage: (Stage) -> Unit,
        presetId: String? = null,
        willSpoofPropsViaRoot: Boolean = false,
    ): OperationOutcome {
        val service = connect(onStage)
        return applyPreserveApnWithService(
            service = service,
            sim = sim,
            target = target,
            layers = layers,
            presetId = presetId,
            willSpoofPropsViaRoot = willSpoofPropsViaRoot,
            onStage = onStage,
        )
    }

    suspend fun applyBothSimsPreserveApn(
        sims: List<SimInfo>,
        target: RegionTarget,
        layers: LayerSelection,
        presetId: String?,
        willSpoofPropsViaRoot: Boolean,
        onStage: (Stage) -> Unit,
    ): OperationOutcome {
        val service = connect(onStage)
        val outcomes = mutableListOf<OperationOutcome>()
        for (sim in sims) {
            outcomes += applyPreserveApnWithService(
                service = service,
                sim = sim,
                target = target,
                layers = layers,
                presetId = presetId,
                willSpoofPropsViaRoot = willSpoofPropsViaRoot,
                onStage = onStage,
            )
        }
        val combinedMessage = outcomes.mapIndexed { idx, out ->
            "=== SIM ${idx + 1} (subId=${out.subId}) [APN-Safe] ===\n${out.message}"
        }.joinToString("\n\n")
        return OperationOutcome(
            kind = OperationKind.APPLY,
            subId = sims.firstOrNull()?.subId ?: -1,
            message = combinedMessage,
            probe = null,
            isError = outcomes.any { it.isError },
            simLayerFailed = false,
            countryLayerFailed = outcomes.any { it.countryLayerFailed },
            imsUnregistered = outcomes.any { it.imsUnregistered },
            imsRecoveryUnconfirmed = outcomes.any { it.imsRecoveryUnconfirmed },
        )
    }

    private suspend fun applyPreserveApnWithService(
        service: ICarrierOverrideService,
        sim: SimInfo,
        target: RegionTarget,
        layers: LayerSelection,
        presetId: String?,
        willSpoofPropsViaRoot: Boolean,
        onStage: (Stage) -> Unit,
    ): OperationOutcome {
        val fingerprint = withContext(io) {
            runCatching { service.readSimFingerprint(sim.subId) }.getOrNull()
        }
        store.reconcileUnboundState(sim.subId, fingerprint)
        val replacedCard = store.prepareForApply(sim.subId, fingerprint)
        if (fingerprint == null) store.markFingerprintUnavailable(sim.subId)

        val realNumeric = if (replacedCard) sim.operatorNumeric else sim.realOperatorNumeric
        val realName = if (replacedCard) sim.operatorName else sim.realOperatorName
        val realCountry = countryIsoForMccMnc(realNumeric).ifEmpty {
            if (replacedCard) sim.countryIso else sim.realCountryIso
        }
        store.captureSimSnapshot(sim.subId, realNumeric, realName)
        store.captureCountrySnapshot(sim.subId, realCountry)
        if (replacedCard || !sim.flags.any) captureDisplayName(service, sim.subId)

        val effectiveCountryLayer = layers.appCountry || !willSpoofPropsViaRoot
        val effectiveSimFlag = willSpoofPropsViaRoot && layers.simIdentity
        val inflate = store.inflateSignalStrength()
        val ltePlus = store.forceLtePlusAggregation()
        val honest = store.honestNetworkAndSignal()
        CarrierConfigBridge.setAospTweaksState(inflate, ltePlus, honest)
        withContext(io) {
            runCatching { service.syncCarrierTweaks(inflate, ltePlus, honest) }
        }
        AppLogger.i(
            "OverrideRepo",
            "applyPreserveApn subId=${sim.subId} slot=${sim.slotIndex} iso=${target.countryIso} carrier=${target.carrierName} rootProps=$willSpoofPropsViaRoot (setCarrierTestOverride SKIPPED)"
        )
        onStage(Stage.RUNNING)
        return runOperation(
            kind = OperationKind.APPLY,
            subId = sim.subId,
            service = service,
            withProbe = false,
            reconcile = { outcome ->
                if (outcome.reportedLayers && !outcome.countryLayerFailed && !outcome.isError) {
                    store.setFlags(
                        subId = sim.subId,
                        simIdentity = effectiveSimFlag,
                        appCountry = effectiveCountryLayer,
                    )
                    store.saveDisguiseConfig(
                        OverrideStore.SavedDisguiseConfig(
                            subId = sim.subId,
                            slotIndex = sim.slotIndex,
                            mccMnc = target.mccMnc,
                            countryIso = target.countryIso,
                            carrierName = target.carrierName,
                            presetId = presetId,
                            simIdentity = effectiveSimFlag,
                            appCountry = effectiveCountryLayer,
                            carrierNameOverride = layers.carrierNameOverride,
                        )
                    )
                }
            },
        ) {
            it.applyRegionOverride(
                sim.subId,
                target.mccMnc,
                target.testImsi,
                target.carrierName,
                target.countryIso.lowercase(Locale.ROOT),
                false, // NEVER invoke ITelephony.setCarrierTestOverride / refreshUiccProfile -> keeps APN & VoLTE intact
                effectiveCountryLayer,
                layers.carrierNameOverride,
            )
        }
    }

    private suspend fun applyWithService(
        service: ICarrierOverrideService,
        sim: SimInfo,
        target: RegionTarget,
        layers: LayerSelection,
        presetId: String?,
        onStage: (Stage) -> Unit,
    ): OperationOutcome {
        val fingerprint = withContext(io) {
            runCatching { service.readSimFingerprint(sim.subId) }.getOrNull()
        }
        store.reconcileUnboundState(sim.subId, fingerprint)
        val replacedCard = store.prepareForApply(sim.subId, fingerprint)
        if (fingerprint == null) store.markFingerprintUnavailable(sim.subId)

        val realNumeric = if (replacedCard) sim.operatorNumeric else sim.realOperatorNumeric
        val realName = if (replacedCard) sim.operatorName else sim.realOperatorName
        val realCountry = countryIsoForMccMnc(realNumeric).ifEmpty {
            if (replacedCard) sim.countryIso else sim.realCountryIso
        }
        store.captureSimSnapshot(sim.subId, realNumeric, realName)
        store.captureCountrySnapshot(
            sim.subId,
            realCountry,
        )
        if (replacedCard || !sim.flags.any) captureDisplayName(service, sim.subId)
        store.markApplyPending(sim.subId, layers.simIdentity, layers.appCountry)
        val inflate = store.inflateSignalStrength()
        val ltePlus = store.forceLtePlusAggregation()
        val honest = store.honestNetworkAndSignal()
        CarrierConfigBridge.setAospTweaksState(inflate, ltePlus, honest)
        withContext(io) {
            runCatching { service.syncCarrierTweaks(inflate, ltePlus, honest) }
        }
        onStage(Stage.RUNNING)
        return runOperation(
            kind = OperationKind.APPLY,
            subId = sim.subId,
            service = service,
            reconcile = { outcome ->
                if (outcome.reportedLayers) {
                    val simSucceeded = layers.simIdentity && !outcome.simLayerFailed
                    val countrySucceeded = layers.appCountry && !outcome.countryLayerFailed
                    store.finishApply(
                        subId = sim.subId,
                        simAttempted = layers.simIdentity,
                        simSucceeded = simSucceeded,
                        countryAttempted = layers.appCountry,
                        countrySucceeded = countrySucceeded,
                    )
                    if (!outcome.isError && (simSucceeded || countrySucceeded)) {
                        store.saveDisguiseConfig(
                            OverrideStore.SavedDisguiseConfig(
                                subId = sim.subId,
                                slotIndex = sim.slotIndex,
                                mccMnc = target.mccMnc,
                                countryIso = target.countryIso,
                                carrierName = target.carrierName,
                                presetId = presetId,
                                simIdentity = layers.simIdentity,
                                appCountry = layers.appCountry,
                                carrierNameOverride = layers.carrierNameOverride,
                            )
                        )
                    }
                }
            },
        ) {
            it.applyRegionOverride(
                sim.subId,
                target.mccMnc,
                target.testImsi,
                target.carrierName,
                target.countryIso.lowercase(Locale.ROOT),
                layers.simIdentity,
                layers.appCountry,
                layers.carrierNameOverride,
            )
        }
    }

    suspend fun applyAospCarrierTweaks(
        sims: List<SimInfo>,
        inflateSignalStrength: Boolean,
        forceLtePlusAggregation: Boolean,
        honestNetworkAndSignal: Boolean = store.honestNetworkAndSignal(),
        onStage: (Stage) -> Unit = {},
    ): OperationOutcome {
        val effectiveInflate = if (FirmwareProfile.isSamsungOneUi()) false else inflateSignalStrength
        val effectiveLtePlus = if (FirmwareProfile.isSamsungOneUi()) false else forceLtePlusAggregation
        CarrierConfigBridge.setAospTweaksState(effectiveInflate, effectiveLtePlus, honestNetworkAndSignal)
        val service = connect(onStage)
        onStage(Stage.RUNNING)
        val targetSims = sims.ifEmpty { return OperationOutcome(OperationKind.APPLY, -1, "No SIM", null, false, false, false) }
        val outcomes = mutableListOf<OperationOutcome>()
        for (sim in targetSims) {
            val savedDisguise = store.savedDisguiseForSlotOrSub(sim.slotIndex, sim.subId)
            val keepCountryLayer = savedDisguise != null && savedDisguise.appCountry &&
                (sim.countryLayerLive || store.flags(sim.subId).appCountry || store.isOverrideActive())
            val countryIso = if (keepCountryLayer) savedDisguise?.countryIso?.lowercase(Locale.ROOT) else null
            val carrierName = if (keepCountryLayer) savedDisguise?.carrierName else null
            val overrideCarrierName = keepCountryLayer && (savedDisguise?.carrierNameOverride == true)
            AppLogger.i(
                "OverrideRepo",
                "applyAospCarrierTweaks subId=${sim.subId} slot=${sim.slotIndex} keepCountry=$keepCountryLayer iso=$countryIso carrier=$carrierName inflate5Bars=$effectiveInflate ltePlus=$effectiveLtePlus honestNet=$honestNetworkAndSignal"
            )
            outcomes += runOperation(
                kind = OperationKind.APPLY,
                subId = sim.subId,
                service = service,
                withProbe = false,
            ) {
                it.applyAospCarrierTweaks(
                    sim.subId,
                    countryIso,
                    carrierName,
                    overrideCarrierName,
                    effectiveInflate,
                    effectiveLtePlus,
                    honestNetworkAndSignal,
                )
            }
        }
        val combinedMessage = outcomes.joinToString("\n\n") { out ->
            "SIM (subId=${out.subId}):\n${out.message}"
        }
        return OperationOutcome(
            kind = OperationKind.APPLY,
            subId = targetSims.first().subId,
            message = combinedMessage,
            probe = null,
            isError = outcomes.any { it.isError },
            simLayerFailed = false,
            countryLayerFailed = outcomes.any { it.countryLayerFailed },
        )
    }

    suspend fun restore(
        sim: SimInfo,
        restoreSimIdentity: Boolean,
        clearAppCountry: Boolean,
        onStage: (Stage) -> Unit,
    ): OperationOutcome {
        val service = connect(onStage)
        val fingerprint = withContext(io) {
            runCatching { service.readSimFingerprint(sim.subId) }.getOrNull()
        }
        store.reconcileUnboundState(sim.subId, fingerprint)
        if (!store.fingerprintMatches(sim.subId, fingerprint)) {
            throw OverrideException(R.string.error_sim_changed)
        }
        val snapshot = store.snapshot(sim.subId)
        val flagsBefore = store.flags(sim.subId)
        CarrierConfigBridge.setAospTweaksState(
            store.inflateSignalStrength(),
            store.forceLtePlusAggregation(),
            store.honestNetworkAndSignal(),
        )
        val skipIccRestore = store.preserveApnMode()
        val effectiveRestoreSim = restoreSimIdentity && !skipIccRestore
        onStage(Stage.RUNNING)
        return runOperation(
            kind = OperationKind.RESTORE,
            subId = sim.subId,
            service = service,
            reconcile = { outcome ->
                if (outcome.reportedLayers) {
                    store.setFlags(
                        subId = sim.subId,
                        simIdentity = if (restoreSimIdentity && !outcome.simLayerFailed) false else null,
                        appCountry = if (clearAppCountry && !outcome.countryLayerFailed) false else null,
                    )
                    if (!store.flags(sim.subId).any) {
                        store.clearSavedDisguiseForSubId(sim.subId)
                    }
                }
            },
        ) {
            it.restoreTransient(
                sim.subId,
                snapshot.mccMnc,
                snapshot.operatorName,
                snapshot.countryIso ?: sim.realCountryIso,
                snapshot.displayName,
                snapshot.displayNameSource,
                networkMayBeLive(flagsBefore) && !skipIccRestore,
                effectiveRestoreSim,
                clearAppCountry,
            )
        }
    }

    suspend fun clearAllCarrierConfig(sim: SimInfo, onStage: (Stage) -> Unit): OperationOutcome {
        val service = connect(onStage)
        onStage(Stage.RUNNING)
        return runOperation(
            kind = OperationKind.CLEAR_ALL,
            subId = sim.subId,
            service = service,
            reconcile = { outcome ->
                if (!outcome.isError) {
                    store.setFlags(subId = sim.subId, appCountry = false)
                }
            },
        ) {
            it.clearAllCarrierConfigOverrides(sim.subId)
        }
    }

    suspend fun refreshApps(
        packages: List<String>,
        wipeMode: WipeMode,
        relaunch: Boolean,
        onStage: (Stage) -> Unit,
    ): OperationOutcome {
        val service = connect(onStage)
        onStage(Stage.RUNNING)
        return runOperation(
            kind = OperationKind.REFRESH_APPS,
            subId = -1,
            service = service,
            withProbe = false,
        ) {
            it.refreshTargetApps(packages.toTypedArray(), wipeMode.wireValue, relaunch)
        }
    }

    /**
     * Re-applies the saved disguise configuration after device boot or periodic timer restart.
     */
    suspend fun restoreSavedDisguiseAfterBoot(
        saved: OverrideStore.SavedDisguiseConfig,
        onStage: (Stage) -> Unit = {},
    ): OperationOutcome {
        val service = connect(onStage)
        val target = RegionTarget(
            mccMnc = saved.mccMnc,
            countryIso = saved.countryIso,
            carrierName = saved.carrierName,
        )
        store.markApplyPending(saved.subId, saved.simIdentity, saved.appCountry)
        val inflate = store.inflateSignalStrength()
        val ltePlus = store.forceLtePlusAggregation()
        val honest = store.honestNetworkAndSignal()
        CarrierConfigBridge.setAospTweaksState(inflate, ltePlus, honest)
        withContext(io) {
            runCatching { service.syncCarrierTweaks(inflate, ltePlus, honest) }
        }
        onStage(Stage.RUNNING)
        return runOperation(
            kind = OperationKind.APPLY,
            subId = saved.subId,
            service = service,
            withProbe = false,
            reconcile = { outcome ->
                if (outcome.reportedLayers) {
                    val simSucceeded = saved.simIdentity && !outcome.simLayerFailed
                    val countrySucceeded = saved.appCountry && !outcome.countryLayerFailed
                    store.finishApply(
                        subId = saved.subId,
                        simAttempted = saved.simIdentity,
                        simSucceeded = simSucceeded,
                        countryAttempted = saved.appCountry,
                        countrySucceeded = countrySucceeded,
                    )
                    if (!outcome.isError && (simSucceeded || countrySucceeded)) {
                        store.saveDisguiseConfig(saved)
                    }
                }
            },
        ) {
            it.applyRegionOverride(
                saved.subId,
                target.mccMnc,
                target.testImsi,
                target.carrierName,
                target.countryIso.lowercase(Locale.ROOT),
                saved.simIdentity,
                saved.appCountry,
                saved.carrierNameOverride,
            )
        }
    }

    /**
     * Immediately masks the in-memory SIM identity (`gsm.sim.operator.numeric`, `iso-country`, `alpha`, `IMSI`)
     * on all saved SIMs in <10ms before the multi-second CarrierConfig instrumentation runs.
     */
    suspend fun fastPreMaskSimIdentity(savedDisguises: List<OverrideStore.SavedDisguiseConfig>) {
        if (savedDisguises.isEmpty()) return
        val service = runCatching { connect {} }.getOrNull() ?: return
        withContext(io) {
            for (saved in savedDisguises) {
                if (!saved.simIdentity) continue
                val target = RegionTarget(
                    mccMnc = saved.mccMnc,
                    countryIso = saved.countryIso,
                    carrierName = saved.carrierName,
                )
                val fastOut = runCatching {
                    service.applySimIdentityFast(
                        saved.subId,
                        target.mccMnc,
                        target.testImsi,
                        target.carrierName,
                    )
                }.getOrElse { "ERR:${it.javaClass.simpleName}:${it.message}" }
                AppLogger.i(
                    "OverrideRepo",
                    "fastPreMaskSimIdentity subId=${saved.subId} slot=${saved.slotIndex} mccMnc=${target.mccMnc} -> ${fastOut.take(120)}"
                )
            }
        }
    }

    suspend fun setAirplaneModeViaService(enabled: Boolean) {
        val service = runCatching { connect {} }.getOrNull() ?: return
        withContext(io) {
            runCatching { service.setAirplaneModeShell(enabled) }
        }
    }

    /**
     * In Shizuku mode (non-root), Google Play Services / Play Store may have started during the
     * lock-screen window before Shizuku became active. Stopping them right after the spoof lands
     * forces them to drop any cached Russian SIM state and re-read the spoofed foreign SIM.
     */
    suspend fun refreshGoogleServicesAfterBootSpoof(countryIso: String = "") {
        val service = runCatching { connect {} }.getOrNull() ?: return
        withContext(io) {
            runCatching { service.scrubGoogleServicesSimCache(countryIso) }
            runCatching {
                service.refreshTargetApps(
                    arrayOf("com.android.vending", "com.google.android.gms"),
                    com.riteldevelopment.carriertestoverride.TargetApps.WIPE_NONE,
                    false,
                )
            }
        }
    }

    private suspend fun captureDisplayName(service: ICarrierOverrideService, subId: Int) {
        if (store.hasDisplayNameSnapshot(subId)) return
        val captured = withContext(io) {
            runCatching { service.readDisplayName(subId) }.getOrNull()
        } ?: return
        store.captureDisplayNameSnapshot(
            subId = subId,
            displayName = captured.getOrNull(0),
            source = captured.getOrNull(1)?.toIntOrNull() ?: OverrideStore.DISPLAY_NAME_SOURCE_NONE,
        )
    }

    private suspend fun connect(onStage: (Stage) -> Unit): ICarrierOverrideService {
        val mode = store.privilegeMode()
        val inflate = store.inflateSignalStrength()
        val ltePlus = store.forceLtePlusAggregation()
        val honest = store.honestNetworkAndSignal()
        CarrierConfigBridge.setAospTweaksState(inflate, ltePlus, honest)
        if (root != null && (mode == PrivilegeMode.ROOT || mode == PrivilegeMode.AUTO)) {
            onStage(Stage.PERMISSION)
            val granted = root.requestRootAccess()
            if (granted) {
                onStage(Stage.BINDING)
                return root.bindRootService().also { svc ->
                    withContext(io) {
                        runCatching { svc.syncCarrierTweaks(inflate, ltePlus, honest) }
                    }
                }
            }
            if (mode == PrivilegeMode.ROOT) {
                throw OverrideException(R.string.error_root_not_granted)
            }
            // In AUTO mode, fall through to Shizuku if Root was unavailable or denied.
        }

        onStage(Stage.HOST)
        host.ensureBound()

        onStage(Stage.SHIZUKU)
        shizuku.awaitBinder()
        shizuku.requireModernApi()

        onStage(Stage.PERMISSION)
        if (!shizuku.requestPermission()) {
            throw OverrideException(R.string.error_shizuku_not_granted)
        }

        onStage(Stage.BINDING)
        return shizuku.bindService().also { svc ->
            withContext(io) {
                runCatching { svc.syncCarrierTweaks(inflate, ltePlus, honest) }
            }
        }
    }

    /**
     * Runs one privileged call and records what it did.
     *
     * `NonCancellable` is load-bearing, not caution. The privileged call is an uninterruptible binder
     * round trip: cancelling the coroutine never stops the write, it only discards the answer. Under a
     * plain `withContext(io)` a cancellation arriving mid-call — the screen being closed is enough,
     * since `onCleared` cancels the job — threw away the outcome *after* the override had landed on the
     * device, so nothing was ever written to the store and the tool forgot a live override existed.
     *
     * [reconcile] runs inside that same region for the same reason. Recording what landed has to be
     * exactly as uncancellable as the landing was, and a caller doing it afterwards is a caller that
     * can be cancelled in between.
     */
    private suspend fun runOperation(
        kind: OperationKind,
        subId: Int,
        service: ICarrierOverrideService,
        withProbe: Boolean = true,
        reconcile: (OperationOutcome) -> Unit = {},
        call: (ICarrierOverrideService) -> String,
    ): OperationOutcome = withContext(io + NonCancellable) {
        val probe = if (!withProbe) null else {
            runCatching { service.inspectRuntime() }.getOrElse { "<binder call failed>" }
        }
        val message = try {
            call(service)
        } catch (throwable: Throwable) {
            "ERROR: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}"
        }
        val outcome = OperationOutcome(
            kind = kind,
            subId = subId,
            message = message,
            probe = probe,
            isError = message.startsWith(ERROR_PREFIX) || message.contains("\n$ERROR_PREFIX"),
            simLayerFailed = LAYER_FAILURE_MARKERS.sim.any(message::contains),
            countryLayerFailed = LAYER_FAILURE_MARKERS.country.any(message::contains),
            imsUnregistered = message.contains(CarrierOverrideUserService.VOICE_STOPPED),
            imsRecoveryUnconfirmed = message.contains(
                CarrierOverrideUserService.IMS_RECOVERY_UNCONFIRMED
            ),
        )
        reconcile(outcome)
        val logMsg = "op=$kind subId=$subId isError=${outcome.isError} simFail=${outcome.simLayerFailed} countryFail=${outcome.countryLayerFailed} msg=${outcome.message.take(240)}"
        if (outcome.isError) {
            AppLogger.w("OverrideRepo", logMsg)
        } else {
            AppLogger.i("OverrideRepo", logMsg)
        }
        outcome
    }

    private companion object {
        const val ERROR_PREFIX = "ERROR:"

        /** The very constants `CarrierOverrideUserService` emits when one layer throws. */
        val LAYER_FAILURE_MARKERS = Markers(
            sim = listOf(
                CarrierOverrideUserService.SIM_LAYER_APPLY_FAILED,
                CarrierOverrideUserService.SIM_LAYER_RESTORE_FAILED,
            ),
            country = listOf(
                CarrierOverrideUserService.COUNTRY_LAYER_APPLY_FAILED,
                CarrierOverrideUserService.COUNTRY_LAYER_RESTORE_FAILED,
            ),
        )
    }

    private data class Markers(val sim: List<String>, val country: List<String>)
}
