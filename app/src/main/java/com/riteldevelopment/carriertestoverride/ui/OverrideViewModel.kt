package com.riteldevelopment.carriertestoverride.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riteldevelopment.carriertestoverride.AppLogger
import com.riteldevelopment.carriertestoverride.BootRestoreReceiver
import com.riteldevelopment.carriertestoverride.BuildConfig
import com.riteldevelopment.carriertestoverride.CarrierConfigBridge
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.AppUpdater
import com.riteldevelopment.carriertestoverride.data.FirmwareProfile
import com.riteldevelopment.carriertestoverride.data.GitHubRelease
import com.riteldevelopment.carriertestoverride.data.InstrumentationHost
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.OperationKind
import com.riteldevelopment.carriertestoverride.data.OperationOutcome
import com.riteldevelopment.carriertestoverride.data.OverrideException
import com.riteldevelopment.carriertestoverride.data.OverrideNotifier
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.RegionTarget
import com.riteldevelopment.carriertestoverride.data.RootController
import com.riteldevelopment.carriertestoverride.data.ShizukuController
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.SimRepository
import com.riteldevelopment.carriertestoverride.data.SimScan
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.data.TargetAppRepository
import com.riteldevelopment.carriertestoverride.data.UpdateCheckResult
import com.riteldevelopment.carriertestoverride.data.WipeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class OverrideViewModel(application: Application) : AndroidViewModel(application) {

    private val store = OverrideStore(application)
    private val detectedOneUiOnStartup = store.enforceOneUiLockIfNeeded()
    private val sims = SimRepository(application, store)
    private val apps = TargetAppRepository(application, store)
    private val notifier = OverrideNotifier(application)
    private val shizuku = ShizukuController()
    private val root = RootController(application)
    private val host = InstrumentationHost(application)
    private val repository = OverrideRepository(shizuku, host, store, root)
    private val initialRecentPresetIds = store.recentPresetIds()
    private val initialPreset = RegionPresets.lastUsedOrDefault(initialRecentPresetIds)
    private val initialActiveDisguise = store.loadActiveDisguise()

    private val _state = MutableStateFlow(
        OverrideUiState(
            device = DeviceInfo(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                apiLevel = Build.VERSION.SDK_INT,
                appVersion = BuildConfig.VERSION_NAME,
                firmware = FirmwareProfile.detect(),
            ),
            privilegeMode = store.privilegeMode(),
            autoRestoreOnBoot = store.autoRestoreOnBoot(),
            bootRadioHoldEnabled = store.bootRadioHoldEnabled(),
            spoofWatchdogEnabled = store.spoofWatchdogEnabled(),
            spoofNetworkOperatorRoot = store.spoofNetworkOperatorRoot(),
            bootRestoreDelaySeconds = store.bootRestoreDelaySeconds(),
            autoRestartIntervalMinutes = store.autoRestartIntervalMinutes(),
            inflateSignalStrength = if (detectedOneUiOnStartup) false else store.inflateSignalStrength(),
            forceLtePlusAggregation = if (detectedOneUiOnStartup) false else store.forceLtePlusAggregation(),
            honestNetworkAndSignal = store.honestNetworkAndSignal(),
            customRatIconsEnabled = store.customRatIconsEnabled(),
            isSamsungOneUi = detectedOneUiOnStartup,
            pixelImsConfig = store.loadPixelImsConfig()
                ?: com.riteldevelopment.carriertestoverride.data.PixelImsConfig(),
            imsRegistered = store.isImsActive(),
            presetId = initialActiveDisguise?.presetId ?: store.editorPresetId(initialPreset.id),
            mccMnc = initialActiveDisguise?.mccMnc?.takeIf { it.isNotBlank() }
                ?: store.editorMccMnc(initialPreset.mccMnc),
            countryIso = initialActiveDisguise?.countryIso?.takeIf { it.isNotBlank() }
                ?: store.editorCountryIso(initialPreset.countryIso),
            carrierName = initialActiveDisguise?.carrierName?.takeIf { it.isNotBlank() }
                ?: store.editorCarrierName(initialPreset.carrier),
            layers = initialActiveDisguise?.let {
                LayerSelection(
                    simIdentity = it.simIdentity,
                    appCountry = it.appCountry,
                    carrierNameOverride = it.carrierNameOverride,
                )
            } ?: store.editorLayers(),
            recentPresetIds = initialRecentPresetIds,
            overlayPermissionGranted = canDrawOverlays(),
            updateGithubRepo = AppUpdater.resolveRepoSlug(store.customUpdateGithubRepo()),
        )
    )
    val state: StateFlow<OverrideUiState> = _state.asStateFlow()

    private var operationJob: Job? = null
    private var refreshJob: Job? = null
    private var shizukuAutoStartJob: Job? = null
    private var updateJob: Job? = null
    @Volatile
    private var autoMinimizeAfterRestorePending: Boolean = false
    private val shizukuBgPrivsGrantedInSession = AtomicBoolean(false)
    /** Null until the user chooses a card or a notification names the restore target. */
    private var explicitSelectedSubId: Int? = null
    @Volatile
    private var activeOperation: OperationControl? = null
    private var activeDiagnosticContext: DiagnosticContext? = null
    private var lastStage: OverrideRepository.Stage? = null
    private var operationStartedAt: Long = 0L
    private val resourcesReleased = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        CarrierConfigBridge.setAospTweaksState(
            store.inflateSignalStrength(),
            store.forceLtePlusAggregation(),
            store.honestNetworkAndSignal(),
        )
        shizuku.start()
        // Do NOT call su / Shell.getShell() in init while the Activity is not yet drawn/focused,
        // otherwise Magisk silently blocks the superuser dialog.
        root.refreshStatusPassive()
        viewModelScope.launch {
            shizuku.status.collect { status ->
                _state.update { it.copy(shizuku = status, overlayPermissionGranted = canDrawOverlays()) }
                if (status is com.riteldevelopment.carriertestoverride.data.ShizukuStatus.Connected &&
                    status.granted && status.privileged
                ) {
                    ensureShizukuBackgroundPrivilegesGranted()
                    if (_state.value.privilegeMode == PrivilegeMode.SHIZUKU &&
                        store.autoRestoreOnBoot() &&
                        !_state.value.sims.any { it.disguised }
                    ) {
                        scheduleShizukuAutoStartAfter15Seconds(
                            autoMinimizeOnComplete = autoMinimizeAfterRestorePending ||
                                !com.riteldevelopment.carriertestoverride.BootRestoreService.isBootCompletedInSession()
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            root.status.collect { status -> _state.update { it.copy(root = status) } }
        }
        refreshSims()
        refreshTargetApps()
        checkForUpdates(openDialog = false)
        if (store.privilegeMode() == PrivilegeMode.SHIZUKU) {
            scheduleShizukuAutoStartAfter15Seconds(
                autoMinimizeOnComplete = !com.riteldevelopment.carriertestoverride.BootRestoreService.isBootCompletedInSession()
            )
        }
    }

    override fun onCleared() {
        val running = operationJob
        running?.cancel()
        refreshJob?.cancel()
        shizukuAutoStartJob?.cancel()
        updateJob?.cancel()
        if (running != null && !running.isCompleted) {
            running.invokeOnCompletion { mainHandler.post { releaseResources() } }
        } else {
            releaseResources()
        }
    }

    private fun releaseResources() {
        if (!resourcesReleased.compareAndSet(false, true)) return
        shizuku.stop()
        host.release()
    }

    private fun canDrawOverlays(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(getApplication())
        } else {
            true
        }

    fun refreshOverlayPermission() {
        val granted = canDrawOverlays()
        _state.update { it.copy(overlayPermissionGranted = granted) }
        if (!granted) {
            ensureShizukuBackgroundPrivilegesGranted(force = true)
        }
    }

    fun openOverlayPermissionSettings() {
        val context = getApplication<Application>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                "package:${context.packageName}".toUri()
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.onFailure {
                val fallback = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:${context.packageName}".toUri()
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(fallback) }
            }
        }
    }

    /**
     * Binds [CarrierOverrideUserService] via Shizuku and runs `syncCarrierTweaks` so that
     * `ensureBackgroundLaunchPrivilegesNow()` executes `appops set SYSTEM_ALERT_WINDOW allow`
     * under Shizuku's UID 2000 as soon as Shizuku is connected — even before any manual apply.
     */
    private fun ensureShizukuBackgroundPrivilegesGranted(force: Boolean = false) {
        if (canDrawOverlays() && shizukuBgPrivsGrantedInSession.get() && !force) return
        val status = _state.value.shizuku
        if (status !is com.riteldevelopment.carriertestoverride.data.ShizukuStatus.Connected ||
            !status.granted || !status.privileged
        ) {
            return
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val svc = shizuku.bindService()
                svc.syncCarrierTweaks(
                    store.inflateSignalStrength(),
                    store.forceLtePlusAggregation(),
                    store.honestNetworkAndSignal(),
                )
                shizukuBgPrivsGrantedInSession.set(true)
            }
            val grantedAfter = canDrawOverlays()
            _state.update { it.copy(overlayPermissionGranted = grantedAfter) }
        }
    }

    /**
     * Called when [com.riteldevelopment.carriertestoverride.MainActivity] is auto-opened after
     * reboot in Shizuku mode (`ACTION_SHIZUKU_BOOT_AUTO_RESTORE`) or resumed before the post-boot
     * Shizuku restore has completed. Waits for Shizuku to start, applies the saved spoof + tweaks,
     * and automatically minimizes `MainActivity` to the background (`moveTaskToBack(true)`).
     */
    fun onShizukuBootAutoRestoreLaunched() {
        if (store.privilegeMode() != PrivilegeMode.SHIZUKU) return
        if (!store.autoRestoreOnBoot()) return
        autoMinimizeAfterRestorePending = true
        _state.update { it.copy(shizukuBootAutoRestoreActive = true) }
        scheduleShizukuAutoStartAfter15Seconds(autoMinimizeOnComplete = true)
    }

    fun ensureShizukuBootRestoreRunning() {
        if (store.privilegeMode() != PrivilegeMode.SHIZUKU) return
        if (!store.autoRestoreOnBoot()) return
        if (com.riteldevelopment.carriertestoverride.BootRestoreService.isBootCompletedInSession() &&
            _state.value.sims.any { it.disguised }
        ) {
            return
        }
        if (shizukuAutoStartJob?.isActive == true) return
        scheduleShizukuAutoStartAfter15Seconds(
            autoMinimizeOnComplete = autoMinimizeAfterRestorePending ||
                !com.riteldevelopment.carriertestoverride.BootRestoreService.isBootCompletedInSession()
        )
    }

    fun consumeAutoMinimizeToBack() {
        _state.update { it.copy(shouldAutoMinimizeToBack = false) }
    }

    private fun completeShizukuBootAutoRestoreIfPending() {
        if (_state.value.privilegeMode != PrivilegeMode.SHIZUKU) return
        val shouldMinimize = autoMinimizeAfterRestorePending ||
            _state.value.shizukuBootAutoRestoreActive ||
            !com.riteldevelopment.carriertestoverride.BootRestoreService.isBootCompletedInSession()
        com.riteldevelopment.carriertestoverride.BootRestoreService.markBootCompletedInSession()
        BootRestoreReceiver.cancelShizukuRetryPulse(getApplication())
        if (!shouldMinimize) return
        autoMinimizeAfterRestorePending = false
        viewModelScope.launch {
            if (store.isImsActive()) {
                runCatching {
                    val current = _state.value
                    val targetSubIds = if (current.pixelImsConfig.syncBothSims) {
                        current.sims.map { it.subId }.ifEmpty { listOf(1, 2) }.toIntArray()
                    } else {
                        intArrayOf(current.selectedSim?.subId ?: 1)
                    }
                    resolveExecutor().applyPixelImsFeatures(targetSubIds, current.pixelImsConfig)
                }
            }
            delay(650L)
            _state.update {
                it.copy(
                    shizukuBootAutoRestoreActive = false,
                    shouldAutoMinimizeToBack = true,
                )
            }
        }
    }

    /**
     * When Shizuku mode is selected, polls up to 120 seconds for Shizuku readiness and SIM state
     * (pulsing `:shizuku_poke` every 2.8s while `Shizuku.pingBinder()` is false so `shizuku_server`'s
     * `ProcessObserver` sees a brand-new foreground PID and pushes its binder to `MainActivity`),
     * applies the saved region override + CarrierConfig tweaks the instant Shizuku connects, and
     * automatically minimizes `MainActivity` to the background when [autoMinimizeOnComplete] is true.
     */
    private fun scheduleShizukuAutoStartAfter15Seconds(autoMinimizeOnComplete: Boolean = false) {
        if (autoMinimizeOnComplete) {
            autoMinimizeAfterRestorePending = true
        }
        shizukuAutoStartJob?.cancel()
        shizukuAutoStartJob = viewModelScope.launch {
            if (_state.value.privilegeMode != PrivilegeMode.SHIZUKU) return@launch
            if (!store.autoRestoreOnBoot()) return@launch
            val savedProfiles = store.loadAllActiveDisguises()
            val hasTweaks = store.hasAnyAospCarrierTweakEnabled()
            val shouldRun = savedProfiles.isNotEmpty() || store.isOverrideActive() || store.hasSavedEditorState() || hasTweaks
            if (!shouldRun) {
                _state.update { it.copy(shizukuBootAutoRestoreActive = false) }
                return@launch
            }

            if (autoMinimizeAfterRestorePending) {
                _state.update { it.copy(shizukuBootAutoRestoreActive = true) }
            }

            val deadline = SystemClock.elapsedRealtime() + 120_000L
            var lastPokeElapsed = 0L
            while (SystemClock.elapsedRealtime() < deadline) {
                if (_state.value.privilegeMode != PrivilegeMode.SHIZUKU) return@launch
                val now = SystemClock.elapsedRealtime()
                if (!rikka.shizuku.Shizuku.pingBinder() && now - lastPokeElapsed >= 2_800L) {
                    lastPokeElapsed = now
                    com.riteldevelopment.carriertestoverride.ShizukuBootstrapActivity.tryLaunch(
                        getApplication(),
                        "viewmodel_poke"
                    )
                }
                refreshShizuku()
                refreshSims()
                val current = _state.value
                if (current.sims.any { it.disguised } && !hasTweaks) {
                    completeShizukuBootAutoRestoreIfPending()
                    return@launch
                }
                val shizukuReady = current.shizuku is com.riteldevelopment.carriertestoverride.data.ShizukuStatus.Connected &&
                    current.shizuku.granted && current.shizuku.privileged
                if (shizukuReady && current.sims.isNotEmpty() && !current.isBusy) {
                    break
                }
                delay(300L)
            }

            if (_state.value.privilegeMode != PrivilegeMode.SHIZUKU) return@launch
            refreshShizuku()
            refreshSims()
            val current = _state.value
            if (current.isBusy) return@launch
            if (current.sims.any { it.disguised }) {
                if (hasTweaks) {
                    applyAospTweaksImmediately(
                        inflateSignalStrength = store.inflateSignalStrength(),
                        forceLtePlusAggregation = store.forceLtePlusAggregation(),
                        honestNetworkAndSignal = store.honestNetworkAndSignal(),
                        allowOnOneUi = true,
                    )
                } else {
                    completeShizukuBootAutoRestoreIfPending()
                }
                return@launch
            }

            val activeSaved = store.loadAllActiveDisguises()
            if (activeSaved.size >= 2 && current.sims.size >= 2) {
                requestApplyBothSims()
            } else if (current.selectedSim != null && (activeSaved.isNotEmpty() || store.isOverrideActive() || store.hasSavedEditorState())) {
                requestApply()
            } else if (hasTweaks) {
                applyAospTweaksImmediately(
                    inflateSignalStrength = store.inflateSignalStrength(),
                    forceLtePlusAggregation = store.forceLtePlusAggregation(),
                    honestNetworkAndSignal = store.honestNetworkAndSignal(),
                    allowOnOneUi = true,
                )
            }
        }
    }

    // ---------------------------------------------------------------- environment

    /** Shizuku or Root Manager can be started, stopped or re-authorised while this screen is backgrounded. */
    fun refreshShizuku() {
        shizuku.refreshStatus()
        root.refreshStatusPassive()
    }

    /** Re-reads what every SIM currently reports. Called on resume and repeatedly after an operation. */
    fun refreshSims() {
        when (val scan = sims.scan()) {
            is SimScan.Success -> {
                notifier.sync(scan.sims)
                val anyDisguised = scan.sims.any { it.disguised }
                val overrideActive = anyDisguised
                val imsActive = store.isImsActive() && anyDisguised
                val activeProfiles = store.loadAllActiveDisguises()
                val promptDue = anyDisguised &&
                    !notifier.canPost() &&
                    !store.notificationPromptShown()
                val scannedSubIds = scan.sims.map(SimInfo::subId)
                val defaultDataSubId = sims.defaultDataSubId()
                _state.update { current ->
                    val syncedResult = if (overrideActive && current.result.tone == ResultTone.IDLE) {
                        val summary = scan.sims.filter { it.disguised }.joinToString(" | ") { s ->
                            "SIM ${s.slotIndex + 1}: ${s.disguiseCountryIso.uppercase()} · ${s.operatorNumeric} · ${s.operatorName}"
                        }
                        ResultState(
                            headline = LocalizedText.resource(R.string.result_disguise_active),
                            detail = buildString {
                                append("Активно (синхронизировано) · ")
                                append(summary)
                                if (imsActive) append(" · Pixel IMS: Активно")
                            },
                            tone = ResultTone.SUCCESS,
                        )
                    } else {
                        current.result
                    }
                    val primarySaved = activeProfiles.firstOrNull()
                    current.copy(
                        sims = scan.sims,
                        slotCount = scan.slotCount,
                        selectedSubId = resolveSelectedSubIdAfterScan(
                            currentSelectedSubId = current.selectedSubId,
                            scannedSubIds = scannedSubIds,
                            defaultDataSubId = defaultDataSubId,
                            selectionIsExplicit = explicitSelectedSubId != null,
                        ),
                        imsRegistered = imsActive || current.imsRegistered,
                        carrierName = if (current.carrierName.isBlank() && primarySaved != null) {
                            primarySaved.carrierName
                        } else {
                            current.carrierName
                        },
                        simScanError = null,
                        notificationPromptDue = promptDue,
                        result = syncedResult,
                    )
                }
            }

            is SimScan.Failure -> _state.update { it.copy(simScanError = scan.message) }
        }
    }

    /** A target app can be installed or removed while this screen is backgrounded. */
    fun refreshTargetApps() = _state.update {
        it.copy(targetApps = apps.scan(), targetAppsAreDefault = apps.usingDefaults())
    }

    /**
     * Opens Shizuku, which is the answer to most of the states this screen can be stuck in.
     *
     * Resolving a launch intent rather than naming an activity: Shizuku's entry point has moved between
     * releases, and a hardcoded component would break on the next one while still looking installed.
     * A missing intent is reported as advice, not as an [android.content.ActivityNotFoundException] —
     * "not installed" is a thing a user can act on.
     */
    fun openShizuku() {
        val context = getApplication<Application>()
        val intent = context.packageManager.getLaunchIntentForPackage(KnownPackages.SHIZUKU)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent == null) {
            return fail(R.string.error_shizuku_missing)
        }
        runCatching { context.startActivity(intent) }.onFailure { throwable ->
            fail(R.string.error_open_shizuku, throwable.javaClass.simpleName)
        }
    }

    /** Opens Android's per-app language page on 13+, and the system language page on older releases. */
    fun openLanguageSettings() {
        val context = getApplication<Application>()
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS).setData(
                "package:${context.packageName}".toUri()
            )
        } else {
            Intent(Settings.ACTION_LOCALE_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { throwable ->
            fail(R.string.error_open_language_settings, throwable.javaClass.simpleName)
        }
    }

    fun openGitHubProject() {
        val url = AppUpdater.projectUrl(resolveUpdateRepoSlug())
        if (url.isNotEmpty()) {
            openExternalUrl(url)
        } else {
            openUpdateDialog()
        }
    }

    fun openGitHubIssue() {
        val url = AppUpdater.issuesUrl(resolveUpdateRepoSlug())
        if (url.isNotEmpty()) {
            openExternalUrl(url)
        } else {
            openUpdateDialog()
        }
    }

    private fun openExternalUrl(url: String) {
        val context = getApplication<Application>()
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { throwable ->
            fail(R.string.error_open_github, throwable.javaClass.simpleName)
        }
    }

    /**
     * Telephony state settles asynchronously after an override, so poll for a few seconds instead of
     * showing a stale identity. Mirrors the 2.x behaviour of 7 reads spread over ~4.8s.
     */
    private fun refreshSimsUntilSettled() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            repeat(SIM_REFRESH_ATTEMPTS) { attempt ->
                refreshSims()
                if (attempt < SIM_REFRESH_ATTEMPTS - 1) delay(SIM_REFRESH_INTERVAL_MS)
            }
        }
    }

    // ---------------------------------------------------------------- editing

    fun selectSim(subId: Int) {
        explicitSelectedSubId = subId
        _state.update { it.copy(selectedSubId = subId) }
    }

    private fun persistEditorState(state: OverrideUiState) {
        store.saveEditorState(
            presetId = state.presetId,
            mccMnc = state.mccMnc,
            countryIso = state.countryIso,
            carrierName = state.carrierName,
            layers = state.layers,
        )
    }

    fun selectPreset(preset: RegionPreset) {
        _state.update {
            it.copy(
                presetId = preset.id,
                mccMnc = preset.mccMnc,
                countryIso = preset.countryIso,
                carrierName = preset.carrier,
            )
        }
        persistEditorState(_state.value)
    }

    fun setMccMnc(value: String) {
        val normalized = normalizeMccMncInput(value)
        val derivedIso = com.riteldevelopment.carriertestoverride.data.countryIsoForMccMnc(normalized)
        _state.update {
            it.copy(
                mccMnc = normalized,
                countryIso = if (derivedIso.isNotBlank()) derivedIso else it.countryIso,
                presetId = null,
            )
        }
        persistEditorState(_state.value)
    }

    fun setCountryIso(value: String) {
        _state.update {
            it.copy(
                countryIso = value.filter(Char::isLetter).take(MAX_ISO).lowercase(Locale.ROOT),
                presetId = null,
            )
        }
        persistEditorState(_state.value)
    }

    fun setCarrierName(value: String) {
        _state.update {
            it.copy(carrierName = value.take(MAX_NAME), presetId = null)
        }
        persistEditorState(_state.value)
    }

    fun setSimIdentityLayer(enabled: Boolean) {
        _state.update {
            it.copy(layers = it.layers.copy(simIdentity = enabled))
        }
        persistEditorState(_state.value)
    }

    fun setAppCountryLayer(enabled: Boolean) {
        _state.update {
            it.copy(layers = it.layers.copy(appCountry = enabled))
        }
        persistEditorState(_state.value)
    }

    fun setCarrierNameOverride(enabled: Boolean) {
        _state.update {
            it.copy(layers = it.layers.copy(carrierNameOverride = enabled))
        }
        persistEditorState(_state.value)
    }

    fun setWipeMode(mode: WipeMode) = _state.update { it.copy(wipeMode = mode) }

    fun setRelaunchApps(enabled: Boolean) = _state.update { it.copy(relaunchApps = enabled) }

    fun setPrivilegeMode(mode: PrivilegeMode) {
        AppLogger.i("ViewModel", "setPrivilegeMode -> $mode")
        store.setPrivilegeMode(mode)
        root.refreshStatus()
        shizuku.refreshStatus()
        _state.update { it.copy(privilegeMode = mode, overlayPermissionGranted = canDrawOverlays()) }
        if (mode == PrivilegeMode.ROOT && !RootController.nativeRootGranted) {
            shizukuAutoStartJob?.cancel()
            requestRootPermissionInteractive()
        } else if (mode == PrivilegeMode.SHIZUKU) {
            ensureShizukuBackgroundPrivilegesGranted(force = true)
            scheduleShizukuAutoStartAfter15Seconds()
        }
    }

    fun setActiveTab(tab: MainScreenTab) {
        _state.update { it.copy(activeTab = tab) }
    }

    fun setAutoRestoreOnBoot(enabled: Boolean) {
        store.setAutoRestoreOnBoot(enabled)
        _state.update { it.copy(autoRestoreOnBoot = enabled, overlayPermissionGranted = canDrawOverlays()) }
        if (enabled && _state.value.privilegeMode == PrivilegeMode.SHIZUKU) {
            ensureShizukuBackgroundPrivilegesGranted(force = true)
        }
    }

    fun setBootRadioHoldEnabled(enabled: Boolean) {
        store.setBootRadioHoldEnabled(enabled)
        _state.update { it.copy(bootRadioHoldEnabled = enabled) }
    }

    fun setSpoofWatchdogEnabled(enabled: Boolean) {
        store.setSpoofWatchdogEnabled(enabled)
        _state.update { it.copy(spoofWatchdogEnabled = enabled) }
        com.riteldevelopment.carriertestoverride.SpoofWatchdog.onToggleChanged(getApplication(), enabled)
    }

    /**
     * Экспериментальный тумблер (только Root): тихо зеркалирует `gsm.operator.numeric`,
     * `gsm.operator.iso-country` и (если включено переименование) `gsm.operator.alpha` через
     * `resetprop -n` под текущую подмену SIM, не затрагивая RIL/APN/CarrierConfig/IMS,
     * чтобы LTE, 5G, VoLTE и VoWiFi продолжали работать без разрывов.
     */
    fun setSpoofNetworkOperatorRoot(enabled: Boolean) {
        AppLogger.i("ViewModel", "setSpoofNetworkOperatorRoot -> $enabled (usingRoot=${_state.value.usingRoot})")
        store.setSpoofNetworkOperatorRoot(enabled)
        _state.update { it.copy(spoofNetworkOperatorRoot = enabled) }
        com.riteldevelopment.carriertestoverride.SpoofWatchdog.onNetworkOperatorSpoofChanged(
            getApplication(),
            enabled,
        )
        viewModelScope.launch {
            if (!_state.value.usingRoot) {
                if (enabled) {
                    _state.update {
                        it.copy(
                            result = ResultState(
                                headline = LocalizedText.Literal("Для подмены сетевого оператора требуется Root"),
                                detail = "Переключите движок на Root (su), чтобы тихо подменять gsm.operator.numeric и gsm.operator.iso-country через resetprop -n.",
                                tone = ResultTone.PARTIAL,
                            )
                        )
                    }
                }
                return@launch
            }
            val executor = resolveExecutor()
            if (!executor.isReady()) {
                fail(R.string.error_root_not_granted)
                return@launch
            }
            if (enabled) {
                val activeDisguises = store.loadAllActiveDisguises()
                if (activeDisguises.isNotEmpty()) {
                    val ok = executor.applySilentNetworkOperatorProps(activeDisguises, store)
                    refreshSims()
                    _state.update {
                        it.copy(
                            result = ResultState(
                                headline = LocalizedText.Literal(
                                    if (ok) "Код и страна сетевого оператора тихо подменены (resetprop -n)"
                                    else "Не удалось подменить gsm.operator.* (проверьте авиарежим и Root)"
                                ),
                                detail = if (ok) {
                                    "gsm.operator.numeric и gsm.operator.iso-country синхронизированы с подменой SIM без перезагрузки CarrierConfig и модема (LTE, 5G, VoLTE и VoWiFi не затронуты)."
                                } else {
                                    "Операция пропущена (например, активен авиарежим) или resetprop вернул ошибку. Подробности в журнале событий."
                                },
                                tone = if (ok) ResultTone.SUCCESS else ResultTone.PARTIAL,
                            )
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            result = ResultState(
                                headline = LocalizedText.Literal("Экспериментальная подмена сетевого оператора включена"),
                                detail = "Применится автоматически (тихо через resetprop -n) сразу после запуска подмены SIM.",
                                tone = ResultTone.IDLE,
                            )
                        )
                    }
                }
            } else {
                val ok = executor.restoreSilentNetworkOperatorProps(store)
                refreshSims()
                _state.update {
                    it.copy(
                        result = ResultState(
                            headline = LocalizedText.Literal("Подмена сетевого оператора отключена"),
                            detail = if (ok) {
                                "Исходные значения gsm.operator.numeric и gsm.operator.iso-country восстановлены."
                            } else {
                                "Переключатель выключен; значения сети обновятся автоматически при следующей регистрации на базовой станции."
                            },
                            tone = ResultTone.IDLE,
                        )
                    )
                }
            }
        }
    }

    fun setBootRestoreDelaySeconds(seconds: Int) {
        val coerced = seconds.coerceIn(0, 600)
        store.setBootRestoreDelaySeconds(coerced)
        _state.update { it.copy(bootRestoreDelaySeconds = coerced) }
    }

    fun setAutoRestartIntervalMinutes(minutes: Int) {
        val coerced = minutes.coerceIn(0, 1440)
        store.setAutoRestartIntervalMinutes(coerced)
        _state.update { it.copy(autoRestartIntervalMinutes = coerced) }
        val context = getApplication<Application>()
        BootRestoreReceiver.schedulePeriodicRestart(context, coerced)
    }

    /**
     * Тумблер 1: «5 полосок сигнала (AOSP)» (`inflate_signal_strength_bool = true`).
     * Автоматически блокируется в `false` на Samsung One UI, сохраняется в SharedPreferences на AOSP
     * и сразу обновляет `PersistableBundle` поверх выбранного оператора или отдельно.
     */
    fun setInflateSignalStrength(enabled: Boolean) {
        if (store.enforceOneUiLockIfNeeded() || _state.value.isSamsungOneUi) {
            _state.update {
                it.copy(
                    isSamsungOneUi = true,
                    inflateSignalStrength = false,
                    forceLtePlusAggregation = false,
                )
            }
            CarrierConfigBridge.setAospTweaksState(false, false, store.honestNetworkAndSignal())
            return
        }
        AppLogger.i("ViewModel", "setInflateSignalStrength -> $enabled")
        store.setInflateSignalStrength(enabled)
        val forceLtePlus = store.forceLtePlusAggregation()
        val honestNetSignal = store.honestNetworkAndSignal()
        CarrierConfigBridge.setAospTweaksState(enabled, forceLtePlus, honestNetSignal)
        _state.update {
            it.copy(
                inflateSignalStrength = enabled,
                forceLtePlusAggregation = forceLtePlus,
                honestNetworkAndSignal = honestNetSignal,
            )
        }
        applyAospTweaksImmediately(enabled, forceLtePlus, honestNetSignal)
    }

    /**
     * Тумблер 2: «Принудительный LTE+ при агрегации (от 2 каналов)»
     * (`hide_lte_plus_data_icon_bool = false`, `lte_plus_threshold_bandwidth_khz_int = 0`, `show_4g_for_lte_data_icon_bool = false`).
     * Автоматически блокируется в `false` на Samsung One UI, сохраняется в SharedPreferences на AOSP
     * и сразу обновляет `PersistableBundle` поверх выбранного оператора или отдельно.
     */
    fun setForceLtePlusAggregation(enabled: Boolean) {
        if (store.enforceOneUiLockIfNeeded() || _state.value.isSamsungOneUi) {
            _state.update {
                it.copy(
                    isSamsungOneUi = true,
                    inflateSignalStrength = false,
                    forceLtePlusAggregation = false,
                )
            }
            CarrierConfigBridge.setAospTweaksState(false, false, store.honestNetworkAndSignal())
            return
        }
        AppLogger.i("ViewModel", "setForceLtePlusAggregation -> $enabled")
        store.setForceLtePlusAggregation(enabled)
        val inflateSignal = store.inflateSignalStrength()
        val honestNetSignal = store.honestNetworkAndSignal()
        CarrierConfigBridge.setAospTweaksState(inflateSignal, enabled, honestNetSignal)
        _state.update {
            it.copy(
                inflateSignalStrength = inflateSignal,
                forceLtePlusAggregation = enabled,
                honestNetworkAndSignal = honestNetSignal,
            )
        }
        applyAospTweaksImmediately(inflateSignal, enabled, honestNetSignal)
    }

    /**
     * Переключатель «Честный индикатор сети и сигнала»:
     * 1. Отключает операторские подмены значков сети (3G/H+ → 4G) и отображает реальный тип сети
     *    (2G, 3G, H+, 4G, 4G+, 5G), а также различает маркетинговый 5G (`5G`) и настоящий
     *    высокоскоростной 5G NSA/SA на бэндах n79 (в Москве) / n78 / n77 / n41 (`5G+`).
     * 2. Совместим с переключателем «5 полосок сигнала» — оба параметра сохраняются независимо
     *    в SharedPreferences, применяются на обе SIM и автоматически восстанавливаются после ребута.
     */
    fun setHonestNetworkAndSignal(enabled: Boolean) {
        AppLogger.i("ViewModel", "setHonestNetworkAndSignal -> $enabled (inflate5Bars=${store.inflateSignalStrength()})")
        store.setHonestNetworkAndSignal(enabled)
        val inflateSignal = store.inflateSignalStrength()
        val forceLtePlus = store.forceLtePlusAggregation()
        CarrierConfigBridge.setAospTweaksState(inflateSignal, forceLtePlus, enabled)
        _state.update {
            it.copy(
                inflateSignalStrength = inflateSignal,
                forceLtePlusAggregation = forceLtePlus,
                honestNetworkAndSignal = enabled,
            )
        }
        applyAospTweaksImmediately(
            inflateSignalStrength = inflateSignal,
            forceLtePlusAggregation = forceLtePlus,
            honestNetworkAndSignal = enabled,
            allowOnOneUi = true,
        )
    }

    /**
     * Sub-toggle for custom status-bar RAT icon mapping via the built-in LSPosed SystemUI hook:
     * GPRS (G) -> "2G", EDGE (E) -> "2G+", UMTS (3G) -> "3G", HSDPA/HSUPA (H) -> "3G",
     * HSPA+/DC-HSPA+ (H+) -> "3G+".
     */
    fun setCustomRatIconsEnabled(enabled: Boolean) {
        AppLogger.i("ViewModel", "setCustomRatIconsEnabled -> $enabled (usingRoot=${_state.value.usingRoot})")
        store.setCustomRatIconsEnabled(enabled)
        _state.update { it.copy(customRatIconsEnabled = enabled) }
        viewModelScope.launch {
            val value = if (enabled) "1" else "0"
            val cmd = "settings put global ${com.riteldevelopment.carriertestoverride.xposed.CountryImsXposedHook.SETTING_CUSTOM_RAT_ICONS} $value"
            val res = withContext(Dispatchers.IO) {
                com.riteldevelopment.carriertestoverride.data.RootController.execRootShell(cmd)
            }
            AppLogger.i("ViewModel", "setCustomRatIconsEnabled Settings.Global=$value ok=${res.isSuccess}")
            _state.update {
                it.copy(
                    result = ResultState(
                        headline = LocalizedText.Literal(
                            if (enabled) "Маппинг значков 2G / 2G+ / 3G / 3G+ включён"
                            else "Стандартные значки сети (G / E / 3G / H / H+) возвращены"
                        ),
                        detail = if (enabled) {
                            if (res.isSuccess) {
                                "G → 2G · E → 2G+ · 3G/H → 3G · H+ → 3G+. Для работы отметьте «Системный интерфейс» (com.android.systemui) в LSPosed для Country IMS и перезагрузите телефон (один раз)."
                            } else {
                                "Настройка сохранена, но запись в Settings.Global требует Root (su)."
                            }
                        } else {
                            "Обновится в статус-баре при следующей перерисовке сети (или после переключения передачи данных)."
                        },
                        tone = if (enabled && !res.isSuccess) ResultTone.PARTIAL else ResultTone.SUCCESS,
                    )
                )
            }
        }
    }

    private fun applyAospTweaksImmediately(
        inflateSignalStrength: Boolean,
        forceLtePlusAggregation: Boolean,
        honestNetworkAndSignal: Boolean = store.honestNetworkAndSignal(),
        allowOnOneUi: Boolean = false,
    ) {
        if (FirmwareProfile.isSamsungOneUi() && !allowOnOneUi && !honestNetworkAndSignal) return
        val current = _state.value
        val activeDisguises = store.loadAllActiveDisguises()
        val syncBothSims = activeDisguises.size >= 2 ||
            current.pixelImsConfig.syncBothSims ||
            current.sims.count { it.disguised } >= 2
        val targetSims = when {
            syncBothSims && current.sims.size >= 2 -> current.sims.take(2)
            current.selectedSim != null -> listOf(current.selectedSim!!)
            current.sims.isNotEmpty() -> listOf(current.sims.first())
            else -> return
        }
        if (operationJob?.isActive == true) return
        runOperation(
            DiagnosticContext(
                operation = OperationKind.APPLY,
                slotIndex = targetSims.first().slotIndex,
                layers = current.layers,
                targetCountry = current.countryIso,
            )
        ) {
            repository.applyAospCarrierTweaks(
                sims = targetSims,
                inflateSignalStrength = inflateSignalStrength,
                forceLtePlusAggregation = forceLtePlusAggregation,
                honestNetworkAndSignal = honestNetworkAndSignal,
                onStage = ::reportStage,
            ).also { outcome ->
                if (!outcome.isError) {
                    reassertActiveSimIdentityAfterCarrierConfigReload(activeDisguises)
                    completeShizukuBootAutoRestoreIfPending()
                }
            }
        }
    }

    private suspend fun reassertActiveSimIdentityAfterCarrierConfigReload(
        activeDisguises: List<OverrideStore.SavedDisguiseConfig>,
    ) {
        if (activeDisguises.isEmpty()) return
        runCatching { repository.fastPreMaskSimIdentity(activeDisguises) }
        if (_state.value.usingRoot) {
            val executor = resolveExecutor()
            val first = activeDisguises.first()
            if (activeDisguises.size >= 2 &&
                activeDisguises.all { it.mccMnc == first.mccMnc && it.countryIso == first.countryIso }
            ) {
                executor.applyAospPixelSystemPropsDualSim(
                    mccMnc = first.mccMnc,
                    countryIso = first.countryIso,
                    carrierName = first.carrierName,
                )
            } else {
                for (d in activeDisguises) {
                    if (!d.simIdentity) continue
                    executor.applyAospPixelSystemProps(
                        subId = d.subId,
                        slotIndex = d.slotIndex,
                        mccMnc = d.mccMnc,
                        countryIso = d.countryIso,
                        carrierName = d.carrierName,
                    )
                }
            }
            if (store.spoofNetworkOperatorRoot()) {
                executor.applySilentNetworkOperatorProps(activeDisguises, store)
            }
        }
    }

    fun refreshRoot() {
        root.refreshStatusPassive()
    }

    /**
     * Explicitly invokes `Shell.getShell { shell -> ... }` via `libsu` to trigger the Magisk / KernelSU / APatch
     * superuser grant dialog and displays `shell.isRoot` status in the result panel.
     */
    fun requestRootPermissionInteractive() {
        root.requestRootInteractive { isRoot, message ->
            _state.update {
                it.copy(
                    privilegeMode = if (isRoot) PrivilegeMode.ROOT else it.privilegeMode,
                    result = ResultState(
                        headline = LocalizedText.Literal(
                            if (isRoot) "Root (su) предоставлен (shell.isRoot = true)"
                            else "Root (su) не получен (shell.isRoot = false)"
                        ),
                        detail = message,
                        tone = if (isRoot) ResultTone.SUCCESS else ResultTone.ERROR,
                    )
                )
            }
            if (isRoot) {
                store.setPrivilegeMode(PrivilegeMode.ROOT)
            }
        }
    }

    /**
     * Receives the result of the native `requestRootAccess()` launched in `MainActivity.onCreate`
     * via `lifecycleScope.launch`.
     */
    fun onNativeRootAccessResult(granted: Boolean) {
        root.applyNativeRootResult(granted)
        if (granted) {
            store.setPrivilegeMode(PrivilegeMode.ROOT)
            _state.update { it.copy(privilegeMode = PrivilegeMode.ROOT) }
            refreshSims()
        }
    }

    fun requestInitialRootOnScreenFocus() {
        // Handled natively in MainActivity.onCreate via lifecycleScope.launch { requestRootAccess() }
    }

    /**
     * Emergency one-tap recovery for cellular modem, radio power (`cell_on=1`), persistent
     * `carrierconfig-override*.xml` files, `sim_country_iso_override`, and `telephony.db` cache.
     */
    fun emergencyRepairModemAndSim() {
        viewModelScope.launch {
            val currentSims = _state.value.sims
            val subIds = currentSims.map { it.subId }.ifEmpty { listOf(1, 2) }.toIntArray()
            val detail = resolveExecutor().emergencyRepairModemAndSimState(subIds)
            store.clearSavedDisguiseConfig()
            store.clearOriginalNetworkOperatorProps()
            store.setOverrideActive(false)
            store.setImsActive(false)
            for (sim in currentSims) {
                store.setFlags(sim.subId, simIdentity = false, appCountry = false)
            }
            refreshSimsUntilSettled()
            _state.update {
                it.copy(
                    imsRegistered = false,
                    result = ResultState(
                        headline = LocalizedText.Literal("Экстренное восстановление сети и модема выполнено"),
                        detail = "Радиомодуль включён (cell_on=1), удалены carrierconfig-override*.xml и sim_country_iso_override, перезапущен com.android.phone.\n$detail",
                        tone = ResultTone.SUCCESS,
                    ),
                )
            }
        }
    }

    fun openRootManager() {
        val context = getApplication<Application>()
        val packages = listOf(
            "com.topjohnwu.magisk",
            "io.github.vvb2060.magisk",
            "me.weishu.kernelsu",
            "me.bmax.apatch",
        )
        val launchIntent = packages.firstNotNullOfOrNull { pkg ->
            context.packageManager.getLaunchIntentForPackage(pkg)
        }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (launchIntent != null) {
            runCatching { context.startActivity(launchIntent) }
        } else {
            requestRootPermissionInteractive()
        }
    }

    private fun resolveExecutor(): com.riteldevelopment.carriertestoverride.data.CommandExecutor {
        val app = getApplication<Application>()
        return if (_state.value.usingRoot) {
            com.riteldevelopment.carriertestoverride.data.RootSuCommandExecutor(app, root)
        } else {
            com.riteldevelopment.carriertestoverride.data.ShizukuCommandExecutor(app, shizuku)
        }
    }

    fun setPixelImsConfig(config: com.riteldevelopment.carriertestoverride.data.PixelImsConfig) {
        store.savePixelImsConfig(config)
        _state.update { it.copy(pixelImsConfig = config) }
    }

    fun applyPixelIms() {
        viewModelScope.launch {
            val current = _state.value
            val executor = resolveExecutor()
            if (!executor.isReady()) {
                fail(
                    if (current.privilegeMode == PrivilegeMode.SHIZUKU) R.string.error_shizuku_not_granted
                    else R.string.error_root_not_granted
                )
                return@launch
            }
            val targetSubIds = if (current.pixelImsConfig.syncBothSims) {
                current.sims.map { it.subId }.ifEmpty { listOf(1, 2) }.toIntArray()
            } else {
                intArrayOf(current.selectedSim?.subId ?: 1)
            }
            val savedDisguises = store.loadAllActiveDisguises()
            val primaryDisguise = savedDisguises.firstOrNull()
            val effectiveConfig = current.pixelImsConfig.copy(
                inflateSignalStrength = store.inflateSignalStrength(),
                forceLtePlusAggregation = store.forceLtePlusAggregation(),
                honestNetworkAndSignal = store.honestNetworkAndSignal(),
                customCarrierName = if (current.pixelImsConfig.customCarrierName.isBlank() && primaryDisguise != null && primaryDisguise.carrierNameOverride) {
                    primaryDisguise.carrierName
                } else {
                    current.pixelImsConfig.customCarrierName
                },
                customCountryIso = if (current.pixelImsConfig.customCountryIso.isBlank() && primaryDisguise != null && primaryDisguise.appCountry) {
                    primaryDisguise.countryIso
                } else {
                    current.pixelImsConfig.customCountryIso
                },
            )
            store.savePixelImsConfig(effectiveConfig)
            AppLogger.i("ViewModel", "applyPixelIms subIds=${targetSubIds.joinToString(",")} inflate5Bars=${effectiveConfig.inflateSignalStrength} ltePlus=${effectiveConfig.forceLtePlusAggregation} honestNet=${effectiveConfig.honestNetworkAndSignal}")
            val detail = executor.applyPixelImsFeatures(targetSubIds, effectiveConfig)
            val isError = detail.startsWith("ERROR:")
            store.setImsActive(!isError)
            if (!isError) {
                reassertActiveSimIdentityAfterCarrierConfigReload(savedDisguises)
            }
            _state.update {
                it.copy(
                    imsRegistered = !isError,
                    result = ResultState(
                        headline = LocalizedText.Literal(
                            if (!isError) "Конфигурация Pixel IMS и 5G применена"
                            else "Ошибка применения Pixel IMS"
                        ),
                        detail = detail,
                        tone = if (!isError) ResultTone.SUCCESS else ResultTone.ERROR,
                    )
                )
            }
        }
    }

    fun resetPixelIms() {
        viewModelScope.launch {
            val current = _state.value
            val executor = resolveExecutor()
            if (!executor.isReady()) {
                fail(
                    if (current.privilegeMode == PrivilegeMode.SHIZUKU) R.string.error_shizuku_not_granted
                    else R.string.error_root_not_granted
                )
                return@launch
            }
            val targetSubIds = if (current.pixelImsConfig.syncBothSims) {
                current.sims.map { it.subId }.ifEmpty { listOf(1, 2) }.toIntArray()
            } else {
                intArrayOf(current.selectedSim?.subId ?: 1)
            }
            val detail = executor.resetPixelImsFeatures(targetSubIds)
            store.setImsActive(false)
            _state.update {
                it.copy(
                    imsRegistered = false,
                    result = ResultState(
                        headline = LocalizedText.Literal("Настройки Pixel IMS сброшены"),
                        detail = detail,
                        tone = ResultTone.IDLE,
                    )
                )
            }
        }
    }

    fun restartImsRegistration() {
        viewModelScope.launch {
            val current = _state.value
            val executor = resolveExecutor()
            if (!executor.isReady()) {
                fail(
                    if (current.privilegeMode == PrivilegeMode.SHIZUKU) R.string.error_shizuku_not_granted
                    else R.string.error_root_not_granted
                )
                return@launch
            }
            val targetSubIds = if (current.pixelImsConfig.syncBothSims) {
                current.sims.map { it.subId }.ifEmpty { listOf(1, 2) }.toIntArray()
            } else {
                intArrayOf(current.selectedSim?.subId ?: 1)
            }
            val detail = executor.restartImsRegistration(targetSubIds)
            val isError = detail.startsWith("ERROR:")
            store.setImsActive(!isError)
            _state.update {
                it.copy(
                    imsRegistered = !isError,
                    result = ResultState(
                        headline = LocalizedText.Literal(
                            if (!isError) "Регистрация IMS перезапущена"
                            else "Ошибка перезапуска IMS"
                        ),
                        detail = detail,
                        tone = if (!isError) ResultTone.SUCCESS else ResultTone.ERROR,
                    )
                )
            }
        }
    }

    fun injectDefaultApn() {
        viewModelScope.launch {
            val current = _state.value
            val executor = resolveExecutor()
            if (!executor.isReady()) {
                fail(
                    if (current.privilegeMode == PrivilegeMode.SHIZUKU) R.string.error_shizuku_not_granted
                    else R.string.error_root_not_granted
                )
                return@launch
            }
            val sim = current.selectedSim
            val subId = sim?.subId ?: 1
            val mccmnc = sim?.operatorNumeric ?: current.mccMnc
            val detail = executor.injectDefaultApn(subId, mccmnc, "Internet", "internet")
            _state.update {
                it.copy(
                    result = ResultState(
                        headline = LocalizedText.Literal("Профиль APN восстановлен"),
                        detail = detail,
                        tone = ResultTone.SUCCESS,
                    )
                )
            }
        }
    }

    fun applyCaptivePortalFix(enableCn: Boolean) {
        viewModelScope.launch {
            val current = _state.value
            val executor = resolveExecutor()
            if (!executor.isReady()) {
                fail(
                    if (current.privilegeMode == PrivilegeMode.SHIZUKU) R.string.error_shizuku_not_granted
                    else R.string.error_root_not_granted
                )
                return@launch
            }
            val detail = executor.applyCaptivePortalFix(enableCn)
            _state.update {
                it.copy(
                    result = ResultState(
                        headline = LocalizedText.Literal("Captive Portal обновлён"),
                        detail = detail,
                        tone = ResultTone.SUCCESS,
                    )
                )
            }
        }
    }

    // ---------------------------------------------------------------- intents

    /** Validates the current selection, then starts the temporary override. */
    fun requestApply() {
        val current = _state.value
        val sim = current.selectedSim ?: return fail(R.string.error_no_sim_selected)

        val layers = current.layers
        if (layers.none) {
            if (
                current.honestNetworkAndSignal ||
                (!current.isSamsungOneUi && (current.inflateSignalStrength || current.forceLtePlusAggregation))
            ) {
                applyAospTweaksImmediately(
                    inflateSignalStrength = current.inflateSignalStrength,
                    forceLtePlusAggregation = current.forceLtePlusAggregation,
                    honestNetworkAndSignal = current.honestNetworkAndSignal,
                    allowOnOneUi = current.honestNetworkAndSignal,
                )
                return
            }
            return fail(R.string.error_enable_layer)
        }
        // Only the SIM identity layer needs loaded IccRecords, so only it needs a READY card. Naming the
        // layer and the actual state beats "the selected SIM is not READY yet", which left the user to
        // guess which of the two switches was the problem.
        if (layers.simIdentity && !sim.isReady) {
            return fail(
                R.string.error_network_needs_ready,
                LocalizedText.resource(R.string.sim_number, sim.slotIndex + 1),
                LocalizedText.resource(SimInfo.simStateNameRes(sim.simState)),
            )
        }

        val mccMnc = current.mccMnc.trim()
        if (layers.simIdentity && !isValidMccMnc(mccMnc)) {
            return fail(R.string.error_invalid_mcc_mnc)
        }
        val iso = current.countryIso.trim().lowercase(Locale.ROOT)
        if (layers.appCountry && !iso.matches(ISO_PATTERN)) {
            return fail(R.string.error_invalid_iso)
        }
        val name = current.carrierName.trim()
        if ((layers.simIdentity || (layers.appCountry && layers.carrierNameOverride)) && name.isEmpty()) {
            return fail(R.string.error_carrier_name_required)
        }

        // Applying the target MCC/MNC over a SIM that already reports it, with no snapshot on file,
        // would freeze the fake value in as the "original". Refuse rather than lose the real one.
        if (layers.simIdentity && mccMnc == sim.operatorNumeric && !store.hasSimSnapshot(sim.subId)) {
            return fail(R.string.error_target_already_reported)
        }

        val presetId = current.presetId
        val target = RegionTarget(mccMnc, iso, name)
        AppLogger.i("ViewModel", "requestApply subId=${sim.subId} slot=${sim.slotIndex} target=$mccMnc/$iso/$name layers=$layers usingRoot=${current.usingRoot}")
        persistEditorState(current)
        runOperation(
            DiagnosticContext(
                operation = OperationKind.APPLY,
                slotIndex = sim.slotIndex,
                layers = layers,
                targetCountry = target.countryIso,
            )
        ) {
            repository.apply(sim, target, layers, ::reportStage, presetId)
                .also { outcome ->
                    if (!outcome.isError) {
                        if (_state.value.usingRoot) {
                            val executor = resolveExecutor()
                            executor.applyAospPixelSystemProps(
                                subId = sim.subId,
                                slotIndex = sim.slotIndex,
                                mccMnc = target.mccMnc,
                                countryIso = target.countryIso,
                                carrierName = target.carrierName,
                            )
                            if (store.spoofNetworkOperatorRoot()) {
                                executor.applySilentNetworkOperatorProps(
                                    disguises = store.loadAllActiveDisguises(),
                                    store = store,
                                )
                            }
                        }
                        rememberApplied(presetId)
                        com.riteldevelopment.carriertestoverride.SpoofWatchdog.onDisguiseApplied(getApplication())
                        completeShizukuBootAutoRestoreIfPending()
                    }
                }
        }
    }

    /**
     * Applies the current editor settings (custom operator name, MCC/MNC, ISO, preset, layers)
     * simultaneously to both SIM 1 and SIM 2 and saves both profiles in [OverrideStore] ONLY
     * after Root or Shizuku privilege is verified and the operation succeeds.
     */
    fun requestApplyBothSims() {
        val current = _state.value
        val targetSims = current.sims.take(2)
        if (targetSims.size < 2) return fail(R.string.error_no_sim_selected)

        val layers = current.layers
        if (layers.none) {
            if (
                current.honestNetworkAndSignal ||
                (!current.isSamsungOneUi && (current.inflateSignalStrength || current.forceLtePlusAggregation))
            ) {
                runOperation(
                    DiagnosticContext(
                        operation = OperationKind.APPLY,
                        slotIndex = 0,
                        layers = layers,
                        targetCountry = current.countryIso,
                    )
                ) {
                    repository.applyAospCarrierTweaks(
                        sims = targetSims,
                        inflateSignalStrength = current.inflateSignalStrength,
                        forceLtePlusAggregation = current.forceLtePlusAggregation,
                        honestNetworkAndSignal = current.honestNetworkAndSignal,
                        onStage = ::reportStage,
                    )
                }
                return
            }
            return fail(R.string.error_enable_layer)
        }

        for (sim in targetSims) {
            if (layers.simIdentity && !sim.isReady) {
                return fail(
                    R.string.error_network_needs_ready,
                    LocalizedText.resource(R.string.sim_number, sim.slotIndex + 1),
                    LocalizedText.resource(SimInfo.simStateNameRes(sim.simState)),
                )
            }
        }

        val mccMnc = current.mccMnc.trim()
        if (layers.simIdentity && !isValidMccMnc(mccMnc)) {
            return fail(R.string.error_invalid_mcc_mnc)
        }
        val iso = current.countryIso.trim().lowercase(Locale.ROOT)
        if (layers.appCountry && !iso.matches(ISO_PATTERN)) {
            return fail(R.string.error_invalid_iso)
        }
        val name = current.carrierName.trim()
        if ((layers.simIdentity || (layers.appCountry && layers.carrierNameOverride)) && name.isEmpty()) {
            return fail(R.string.error_carrier_name_required)
        }

        val presetId = current.presetId
        val target = RegionTarget(mccMnc, iso, name)
        persistEditorState(current)

        runOperation(
            DiagnosticContext(
                operation = OperationKind.APPLY,
                slotIndex = 0,
                layers = layers,
                targetCountry = target.countryIso,
            )
        ) {
            repository.applyBothSims(targetSims, target, layers, presetId, ::reportStage)
                .also { outcome ->
                    if (!outcome.isError) {
                        if (_state.value.usingRoot) {
                            resolveExecutor().applyAospPixelSystemPropsDualSim(
                                mccMnc = target.mccMnc,
                                countryIso = target.countryIso,
                                carrierName = target.carrierName,
                            )
                        }
                        store.saveDisguiseConfigsForBothSims(
                            targetSims.map { sim ->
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
                            }
                        )
                        if (_state.value.usingRoot && store.spoofNetworkOperatorRoot()) {
                            resolveExecutor().applySilentNetworkOperatorProps(
                                disguises = store.loadAllActiveDisguises(),
                                store = store,
                            )
                        }
                        rememberApplied(presetId)
                        com.riteldevelopment.carriertestoverride.SpoofWatchdog.onDisguiseApplied(getApplication())
                        completeShizukuBootAutoRestoreIfPending()
                    }
                }
        }
    }

    fun requestRestore() {
        val current = _state.value
        val sim = current.selectedSim ?: return fail(R.string.error_no_sim_selected)
        val flags = store.flags(sim.subId)
        if (!flags.any) {
            _state.update { it.copy(dialog = DialogRequest.RestoreWithoutMarkers(sim)) }
            return
        }
        startRestore(sim, restoreSim = flags.simIdentity, clearCountry = flags.appCountry)
    }

    /**
     * The Restore button on the ongoing notification.
     *
     * Runs without a confirmation, which every other privileged path here asks for. Restore is the one
     * operation that only ever takes state away — it puts the SIM back to what was captured before the
     * first override — so the thing a confirmation exists to prevent cannot happen, and the button is
     * pressed precisely by someone who has just noticed their phone is disguised and wants it to stop.
     *
     * A stale notification is answered quietly. The layer flags, not the notification, decide what gets
     * undone, so a button pressed after the override is already gone finds nothing to do and says
     * nothing — rather than opening the "no markers on this SIM" dialog, which is a question about a
     * situation the user did not create.
     */
    fun restoreFromNotification(subId: Int) {
        // Not silent, unlike the stale case below: the SIM this notice was about is gone from the phone,
        // so the override cannot be undone from here, and a button that does nothing at all would leave
        // the user believing it had been.
        val sim = _state.value.sims.firstOrNull { it.subId == subId }
            ?: return fail(R.string.error_sim_removed)
        explicitSelectedSubId = subId
        _state.update { it.copy(selectedSubId = subId) }
        val flags = store.flags(subId)
        if (!flags.any) return
        startRestore(sim, restoreSim = flags.simIdentity, clearCountry = flags.appCountry)
    }

    /**
     * Records that the notification permission has been asked for, and stops asking.
     *
     * Called by the screen as it launches the system dialog rather than when the answer comes back. A
     * refusal and a grant are the same thing here — the app asked once, and the flag has to be set
     * before the state next recomputes, or the same dialog is requested again on the next scan.
     */
    fun markNotificationPromptShown() {
        store.markNotificationPromptShown()
        _state.update { it.copy(notificationPromptDue = false) }
    }

    fun requestClearAll() {
        val sim = _state.value.selectedSim ?: return fail(R.string.error_no_sim_selected)
        _state.update { it.copy(dialog = DialogRequest.ConfirmClearAll(sim)) }
    }

    /** Wiping data signs the user out of the app, so that one variant needs an answer first. */
    fun requestRefreshApps(app: TargetApp) {
        if (!app.installed) return fail(R.string.error_app_not_installed, app.label)
        if (_state.value.wipeMode.destructive) {
            _state.update { it.copy(dialog = DialogRequest.ConfirmWipeData(listOf(app))) }
            return
        }
        startRefreshApps(listOf(app))
    }

    /**
     * Opens the target-app chooser, then fills it in.
     *
     * The dialog is shown before its contents exist. Labelling every launchable app takes long enough
     * to notice, and a button that does nothing for a second reads as broken — so the dialog opens
     * immediately and says it is still reading.
     */
    fun requestChooseTargetApps() {
        if (_state.value.isBusy) return
        _state.update {
            it.copy(
                dialog = DialogRequest.ChooseTargetApps(
                    available = emptyList(),
                    selected = apps.selectedPackages().toSet(),
                    loading = true,
                )
            )
        }
        viewModelScope.launch {
            val available = apps.installedApps()
            _state.update { current ->
                // The user may have dismissed it, or opened a different dialog, while this loaded.
                val dialog = current.dialog as? DialogRequest.ChooseTargetApps ?: return@update current
                current.copy(dialog = dialog.copy(available = available, loading = false))
            }
        }
    }

    fun toggleTargetApp(packageName: String) = _state.update { current ->
        val dialog = current.dialog as? DialogRequest.ChooseTargetApps ?: return@update current
        val selected = if (packageName in dialog.selected) {
            dialog.selected - packageName
        } else {
            dialog.selected + packageName
        }
        current.copy(dialog = dialog.copy(selected = selected))
    }

    /**
     * Saves the choice, ordered as the picker showed it so the panel does not reshuffle on save.
     *
     * An empty selection is saved as an empty selection. It means "stop nothing", and answering it by
     * quietly falling back to the defaults would be the tool overruling the user.
     */
    fun confirmTargetApps(dialog: DialogRequest.ChooseTargetApps) {
        dismissDialog()
        val ordered = dialog.available.map { it.packageName }.filter { it in dialog.selected }
        // available unions the current selection in, so this should always be empty. Appending rather
        // than dropping means that if it ever is not, the tool keeps acting on what the user ticked.
        val unlisted = dialog.selected - ordered.toSet()
        apps.select(ordered + unlisted)
        refreshTargetApps()
    }

    /** Forgets the custom list so the built-in defaults apply again. */
    fun resetTargetApps() {
        dismissDialog()
        apps.resetToDefaults()
        refreshTargetApps()
    }

    fun dismissDialog() = _state.update { it.copy(dialog = null) }

    // ---------------------------------------------------------------- background logs

    fun openLogsDialog() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            val stats = AppLogger.stats(app)
            val report = AppLogger.buildFullReport(app)
            val kb = String.format(Locale.US, "%.1f", stats.fileSizeBytes / 1024.0)
            val summary = "Записей: ${stats.lineCount} · Размер: $kb КБ (сохраняется в фоне и переживает перезагрузку)"
            _state.update {
                it.copy(dialog = DialogRequest.ViewLogs(content = report, summary = summary))
            }
        }
    }

    fun refreshLogsDialog() {
        openLogsDialog()
    }

    fun copyLogsToClipboard() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            val report = AppLogger.buildFullReport(app)
            mainHandler.post {
                runCatching {
                    val cm = app.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("Country IMS Diagnostic Log", report))
                }
                _state.update {
                    it.copy(
                        result = ResultState(
                            headline = LocalizedText.Literal("Журнал событий скопирован в буфер обмена"),
                            detail = "Вставьте лог в сообщение — он уже содержит снимок SIM/CarrierConfig и всю историю фоновых событий.",
                            tone = ResultTone.SUCCESS,
                        )
                    )
                }
            }
        }
    }

    fun shareLogs() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            val report = AppLogger.buildFullReport(app)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Country IMS Diagnostic Log")
                putExtra(Intent.EXTRA_TEXT, report)
            }
            val chooser = Intent.createChooser(shareIntent, "Отправить журнал событий").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            mainHandler.post {
                runCatching { app.startActivity(chooser) }
            }
        }
    }

    fun clearLogs() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val app = getApplication<Application>()
            AppLogger.clear(app)
            val stats = AppLogger.stats(app)
            val report = AppLogger.buildFullReport(app)
            val kb = String.format(Locale.US, "%.1f", stats.fileSizeBytes / 1024.0)
            val summary = "Записей: ${stats.lineCount} · Размер: $kb КБ (журнал очищен)"
            _state.update {
                it.copy(dialog = DialogRequest.ViewLogs(content = report, summary = summary))
            }
        }
    }

    // ---------------------------------------------------------------- github releases updater

    private fun resolveUpdateRepoSlug(): String =
        AppUpdater.resolveRepoSlug(store.customUpdateGithubRepo())

    fun setUpdateGithubRepo(rawRepo: String) {
        val trimmed = rawRepo.trim()
        if (trimmed.isEmpty()) {
            store.setCustomUpdateGithubRepo("")
            val autoRepo = AppUpdater.resolveRepoSlug("")
            _state.update { it.copy(updateGithubRepo = autoRepo) }
            checkForUpdates(openDialog = true)
            return
        }
        val normalized = AppUpdater.normalizeRepoSlug(trimmed)
        if (normalized.isEmpty()) {
            val currentSlug = resolveUpdateRepoSlug()
            _state.update {
                it.copy(
                    appUpdate = AppUpdateUiState.Error(
                        message = "Укажите репозиторий в формате владелец/репозиторий или ссылку https://github.com/владелец/репозиторий",
                        releasesUrl = AppUpdater.releasesUrl(currentSlug),
                        repoSlug = currentSlug,
                    ),
                    dialog = DialogRequest.AppUpdate,
                )
            }
            return
        }
        store.setCustomUpdateGithubRepo(normalized)
        _state.update { it.copy(updateGithubRepo = normalized) }
        checkForUpdates(openDialog = true)
    }

    fun openUpdateDialog() {
        val current = _state.value.appUpdate
        if (current is AppUpdateUiState.Idle) {
            checkForUpdates(openDialog = true)
        } else {
            _state.update { it.copy(dialog = DialogRequest.AppUpdate) }
        }
    }

    fun checkForUpdates(openDialog: Boolean = true) {
        val activeState = _state.value.appUpdate
        if (activeState is AppUpdateUiState.Downloading) {
            if (openDialog) {
                _state.update { it.copy(dialog = DialogRequest.AppUpdate) }
            }
            return
        }
        val repoSlug = resolveUpdateRepoSlug()
        _state.update { it.copy(updateGithubRepo = repoSlug) }
        if (repoSlug.isEmpty()) {
            if (openDialog) {
                _state.update {
                    it.copy(
                        appUpdate = AppUpdateUiState.RepoNotConfigured,
                        dialog = DialogRequest.AppUpdate,
                    )
                }
            }
            return
        }
        updateJob?.cancel()
        if (openDialog) {
            _state.update {
                it.copy(
                    appUpdate = AppUpdateUiState.Checking(repoSlug = repoSlug),
                    dialog = DialogRequest.AppUpdate,
                )
            }
        }
        updateJob = viewModelScope.launch {
            when (val res = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME, repoSlug)) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _state.update {
                        it.copy(
                            appUpdate = AppUpdateUiState.Available(
                                release = res.release,
                                currentVersion = res.currentVersion,
                                repoSlug = res.repoSlug,
                            ),
                            dialog = if (openDialog) DialogRequest.AppUpdate else it.dialog,
                        )
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    _state.update {
                        it.copy(
                            appUpdate = if (openDialog) {
                                AppUpdateUiState.UpToDate(
                                    currentVersion = res.currentVersion,
                                    latestTag = res.latestTag,
                                    releaseUrl = res.releaseUrl,
                                    repoSlug = res.repoSlug,
                                    latestRelease = res.latestRelease,
                                )
                            } else {
                                AppUpdateUiState.Idle
                            }
                        )
                    }
                }
                is UpdateCheckResult.NoReleases -> {
                    _state.update {
                        it.copy(
                            appUpdate = if (openDialog) {
                                AppUpdateUiState.NoReleases(
                                    releasesUrl = res.releasesUrl,
                                    repoSlug = res.repoSlug,
                                )
                            } else {
                                AppUpdateUiState.Idle
                            }
                        )
                    }
                }
                UpdateCheckResult.RepoNotConfigured -> {
                    _state.update {
                        it.copy(
                            appUpdate = if (openDialog) AppUpdateUiState.RepoNotConfigured else AppUpdateUiState.Idle,
                        )
                    }
                }
                is UpdateCheckResult.Error -> {
                    _state.update {
                        it.copy(
                            appUpdate = if (openDialog) {
                                AppUpdateUiState.Error(
                                    message = res.message,
                                    releasesUrl = res.releasesUrl,
                                    repoSlug = res.repoSlug,
                                )
                            } else {
                                AppUpdateUiState.Idle
                            }
                        )
                    }
                }
            }
        }
    }

    fun downloadAndInstallUpdate(release: GitHubRelease) {
        val repoSlug = resolveUpdateRepoSlug()
        val fallbackReleases = AppUpdater.releasesUrl(repoSlug)
        val asset = release.apkAsset
        if (asset == null) {
            val targetUrl = release.htmlUrl.ifBlank { fallbackReleases }
            if (targetUrl.isNotEmpty()) openExternalUrl(targetUrl)
            return
        }
        if (_state.value.appUpdate is AppUpdateUiState.Downloading) return
        updateJob?.cancel()
        _state.update {
            it.copy(
                appUpdate = AppUpdateUiState.Downloading(
                    release = release,
                    progressPercent = 0,
                    repoSlug = repoSlug,
                ),
                dialog = DialogRequest.AppUpdate,
            )
        }
        updateJob = viewModelScope.launch {
            val app = getApplication<Application>()
            runCatching {
                AppUpdater.downloadApk(app, asset) { pct ->
                    _state.update { cur ->
                        if (cur.appUpdate is AppUpdateUiState.Downloading) {
                            cur.copy(
                                appUpdate = AppUpdateUiState.Downloading(
                                    release = release,
                                    progressPercent = pct,
                                    repoSlug = repoSlug,
                                )
                            )
                        } else {
                            cur
                        }
                    }
                }
            }.onSuccess { apkFile ->
                val canInstall = AppUpdater.canRequestPackageInstalls(app)
                if (canInstall) {
                    val launched = AppUpdater.launchApkInstall(app, apkFile)
                    _state.update {
                        it.copy(
                            appUpdate = AppUpdateUiState.ReadyToInstall(
                                release = release,
                                apkPath = apkFile.absolutePath,
                                needsInstallPermission = !launched,
                                repoSlug = repoSlug,
                            )
                        )
                    }
                } else {
                    AppUpdater.openInstallUnknownAppsSettings(app)
                    _state.update {
                        it.copy(
                            appUpdate = AppUpdateUiState.ReadyToInstall(
                                release = release,
                                apkPath = apkFile.absolutePath,
                                needsInstallPermission = true,
                                repoSlug = repoSlug,
                            )
                        )
                    }
                }
            }.onFailure { t ->
                AppLogger.e("ViewModel", "Failed downloading update APK", t)
                _state.update {
                    it.copy(
                        appUpdate = AppUpdateUiState.Error(
                            message = "Не удалось скачать APK: ${t.message ?: t.javaClass.simpleName}",
                            releasesUrl = release.htmlUrl.ifBlank { fallbackReleases },
                            repoSlug = repoSlug,
                        )
                    )
                }
            }
        }
    }

    fun installDownloadedApk(release: GitHubRelease, apkPath: String) {
        val repoSlug = resolveUpdateRepoSlug()
        val app = getApplication<Application>()
        val file = java.io.File(apkPath)
        if (!file.exists()) {
            downloadAndInstallUpdate(release)
            return
        }
        if (!AppUpdater.canRequestPackageInstalls(app)) {
            AppUpdater.openInstallUnknownAppsSettings(app)
            _state.update {
                it.copy(
                    appUpdate = AppUpdateUiState.ReadyToInstall(
                        release = release,
                        apkPath = apkPath,
                        needsInstallPermission = true,
                        repoSlug = repoSlug,
                    )
                )
            }
            return
        }
        val launched = AppUpdater.launchApkInstall(app, file)
        _state.update {
            it.copy(
                appUpdate = AppUpdateUiState.ReadyToInstall(
                    release = release,
                    apkPath = apkPath,
                    needsInstallPermission = !launched,
                    repoSlug = repoSlug,
                )
            )
        }
    }

    fun openReleasePage(url: String) {
        val target = url.ifBlank { AppUpdater.releasesUrl(resolveUpdateRepoSlug()) }
        if (target.isNotEmpty()) {
            openExternalUrl(target)
        }
    }

    /**
     * Only reports a cancellation that actually happened.
     *
     * Claiming "cancelled" over an operation that had in fact already completed would be the worst lie
     * this screen can tell: the user would leave a live telephony override in place believing nothing was
     * written, and never run a restore. So a job that is no longer active keeps its real result.
     */
    fun cancelOperation() {
        val control = activeOperation ?: return
        val job = control.job ?: return
        if (!job.isActive || !control.cancellationRequested.compareAndSet(false, true)) return
        val context = activeDiagnosticContext
        val diagnostic = context?.let {
            diagnosticFor(
                context = it,
                result = ResultTone.IDLE,
                failure = DiagnosticFailure.CANCELLED,
            )
        }
        // Result publication and cancellation race on different dispatcher threads. Whichever side
        // wins this CAS owns the visible result; the other side must leave it untouched.
        if (control.resultPublished.compareAndSet(false, true) && activeOperation === control) {
            _state.update {
                it.copy(
                    busy = null,
                    result = ResultState(
                        LocalizedText.resource(R.string.result_cancelled),
                        tone = ResultTone.IDLE,
                        diagnostic = diagnostic,
                    ),
                )
            }
        }
        job.cancel()
    }

    // ---------------------------------------------------------------- confirmed actions

    /** The user chose to restore using the current layer switches despite having no markers. */
    fun confirmRestoreWithoutMarkers(sim: SimInfo) {
        dismissDialog()
        val layers = _state.value.layers
        startRestore(sim, restoreSim = layers.simIdentity, clearCountry = layers.appCountry)
    }

    fun confirmClearAll(sim: SimInfo) {
        dismissDialog()
        runOperation(
            DiagnosticContext(operation = OperationKind.CLEAR_ALL, slotIndex = sim.slotIndex)
        ) { repository.clearAllCarrierConfig(sim, ::reportStage) }
    }

    fun confirmWipeData(apps: List<TargetApp>) {
        dismissDialog()
        startRefreshApps(apps)
    }

    private fun startRestore(sim: SimInfo, restoreSim: Boolean, clearCountry: Boolean) {
        if (!restoreSim && !clearCountry) return fail(R.string.error_enable_layer)
        runOperation(
            DiagnosticContext(
                operation = OperationKind.RESTORE,
                slotIndex = sim.slotIndex,
                layers = LayerSelection(
                    simIdentity = restoreSim,
                    appCountry = clearCountry,
                    carrierNameOverride = false,
                ),
            )
        ) {
            repository.restore(sim, restoreSim, clearCountry, ::reportStage).also { outcome ->
                if (!outcome.isError && _state.value.usingRoot) {
                    val executor = resolveExecutor()
                    val remaining = store.loadAllActiveDisguises()
                    if (remaining.isEmpty()) {
                        executor.restoreSilentNetworkOperatorProps(store)
                    } else if (store.spoofNetworkOperatorRoot()) {
                        executor.restoreSilentNetworkOperatorProps(store)
                        executor.applySilentNetworkOperatorProps(remaining, store)
                    }
                    com.riteldevelopment.carriertestoverride.SpoofWatchdog.syncServiceStateListeners(getApplication())
                }
            }
        }
    }

    /**
     * Records an applied region for the chip row.
     *
     * Presets only: a chip renders a country, a carrier and a code, and a hand-typed target has no
     * catalog entry to render from. Successful applies only: the row is a shortcut to things that
     * worked, not a log of what was attempted.
     */
    private fun rememberApplied(presetId: String?) {
        if (presetId == null) return
        store.rememberPreset(presetId)
        _state.update { it.copy(recentPresetIds = store.recentPresetIds()) }
    }

    private fun startRefreshApps(targets: List<TargetApp>) {
        val current = _state.value
        runOperation(
            DiagnosticContext(
                operation = OperationKind.REFRESH_APPS,
                targetAppCount = targets.size,
            )
        ) {
            repository.refreshApps(
                packages = targets.map { it.packageName },
                wipeMode = current.wipeMode,
                relaunch = current.relaunchApps,
                onStage = ::reportStage,
            )
        }
    }

    // ---------------------------------------------------------------- execution

    private fun runOperation(context: DiagnosticContext, block: suspend () -> OperationOutcome) {
        if (operationJob?.isActive == true) return
        // Started lazily so `self` is assigned before the body can reach its own `finally`. Without the
        // identity check below, a cancelled job unwinding late would clear the handle of whichever
        // operation started after it, and the guard above would then wave a second concurrent operation
        // through onto the same subId.
        var self: Job? = null
        val control = OperationControl()
        activeOperation = control
        activeDiagnosticContext = context
        lastStage = null
        operationStartedAt = SystemClock.elapsedRealtime()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val outcome = block()
                publishResult(control) {
                    _state.update { it.copy(busy = null, result = outcome.toResultState(context)) }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (expected: OverrideException) {
                publishResult(control) {
                    _state.update {
                        it.copy(
                            busy = null,
                            result = ResultState(
                                expected.localizedText(),
                                tone = ResultTone.ERROR,
                                diagnostic = diagnosticFor(
                                    context = context,
                                    result = ResultTone.ERROR,
                                    failure = DiagnosticFailure.VALIDATION,
                                    exception = expected.javaClass.simpleName,
                                ),
                            ),
                        )
                    }
                }
            } catch (throwable: Throwable) {
                publishResult(control) {
                    _state.update {
                        it.copy(
                            busy = null,
                            result = ResultState(
                                headline = LocalizedText.resource(R.string.result_operation_failed),
                                detail = "${throwable.javaClass.name}: ${throwable.message.orEmpty()}",
                                tone = ResultTone.ERROR,
                                diagnostic = diagnosticFor(
                                    context = context,
                                    result = ResultTone.ERROR,
                                    failure = DiagnosticFailure.OPERATION,
                                    exception = throwable.javaClass.simpleName,
                                ),
                            ),
                        )
                    }
                }
            } finally {
                if (operationJob === self && activeOperation === control) {
                    operationJob = null
                    activeOperation = null
                    activeDiagnosticContext = null
                    lastStage = null
                    operationStartedAt = 0L
                }
                refreshSimsUntilSettled()
            }
        }
        self = job
        control.job = job
        operationJob = job
        job.start()
    }

    /** Publishes at most one terminal result for this operation, winning against cancellation atomically. */
    private inline fun publishResult(control: OperationControl, publish: () -> Unit) {
        if (activeOperation !== control || control.cancellationRequested.get()) return
        if (control.resultPublished.compareAndSet(false, true)) publish()
    }

    private fun reportStage(stage: OverrideRepository.Stage) {
        lastStage = stage
        _state.update { it.copy(busy = BusyState(stage)) }
    }

    private fun fail(@StringRes messageRes: Int, vararg args: Any) {
        _state.update {
            it.copy(
                result = ResultState(
                    LocalizedText.resource(messageRes, *args),
                    tone = ResultTone.ERROR,
                    diagnostic = diagnosticFor(
                        context = null,
                        result = ResultTone.ERROR,
                        failure = DiagnosticFailure.VALIDATION,
                    ),
                )
            )
        }
    }

    private fun OperationOutcome.toResultState(context: DiagnosticContext): ResultState {
        val partial = simLayerFailed || countryLayerFailed
        // `partial` is tested first, and that order is the whole point. Every per-layer failure is
        // reported with an "ERROR: " prefix, so `isError` is always true when one layer failed too —
        // testing it first made PARTIAL unreachable and told the user "Operation failed" after a run
        // where the other layer had in fact been written. That is the one wrong answer here, because a
        // user who believes nothing landed never runs a restore.
        val tone = when {
            partial -> ResultTone.PARTIAL
            isError -> ResultTone.ERROR
            // Everything the user asked for landed, so this is not an error — but a green "Region
            // applied" on a phone that can no longer take calls is a lie of omission. PARTIAL is the
            // tone that means "it worked, and you still need to look at this".
            imsUnregistered || imsRecoveryUnconfirmed -> ResultTone.PARTIAL
            else -> ResultTone.SUCCESS
        }
        val headlineRes = when {
            simLayerFailed && countryLayerFailed -> R.string.result_operation_failed
            countryLayerFailed -> R.string.result_country_layer_failed
            simLayerFailed -> R.string.result_network_layer_failed
            isError -> R.string.result_operation_failed
            imsUnregistered -> R.string.result_disguise_ims_unregistered
            imsRecoveryUnconfirmed -> R.string.result_restore_unconfirmed
            kind == OperationKind.APPLY -> R.string.result_disguise_active
            kind == OperationKind.RESTORE -> R.string.result_restored
            kind == OperationKind.REFRESH_APPS -> R.string.result_apps_refreshed
            else -> R.string.result_all_carrier_config_cleared
        }
        return ResultState(
            headline = LocalizedText.resource(headlineRes),
            detail = message,
            probe = probe,
            tone = tone,
            diagnostic = diagnosticFor(
                context = context,
                result = tone,
                failure = when {
                    simLayerFailed && countryLayerFailed -> DiagnosticFailure.MULTIPLE_LAYERS
                    simLayerFailed -> DiagnosticFailure.SIM_LAYER
                    countryLayerFailed -> DiagnosticFailure.COUNTRY_LAYER
                    imsUnregistered || imsRecoveryUnconfirmed -> DiagnosticFailure.IMS
                    isError -> DiagnosticFailure.OPERATION
                    else -> DiagnosticFailure.NONE
                },
                ims = diagnosticIms(),
                runtime = DiagnosticReport.runtime(
                    probe = probe,
                    requested = kind != OperationKind.REFRESH_APPS,
                ),
            ),
        )
    }

    private fun diagnosticFor(
        context: DiagnosticContext?,
        result: ResultTone,
        failure: DiagnosticFailure,
        ims: DiagnosticIms = DiagnosticIms.UNKNOWN,
        runtime: DiagnosticRuntime = DiagnosticRuntime.NOT_REQUESTED,
        exception: String? = null,
    ): DiagnosticReport = DiagnosticReport(
        appVersion = _state.value.device.appVersion,
        manufacturer = _state.value.device.manufacturer,
        model = _state.value.device.model,
        apiLevel = _state.value.device.apiLevel,
        operation = context?.operation,
        slotIndex = context?.slotIndex?.plus(1),
        layers = DiagnosticReport.layers(context?.layers),
        targetCountry = context?.targetCountry,
        targetAppCount = context?.targetAppCount ?: 0,
        result = result,
        ims = ims,
        shizuku = DiagnosticReport.shizuku(_state.value.shizuku),
        stage = lastStage,
        failure = failure,
        runtime = runtime,
        exception = exception,
        durationMs = operationStartedAt.takeIf { it > 0L }
            ?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) },
    )

    private class OperationControl {
        @Volatile
        var job: Job? = null
        val cancellationRequested = AtomicBoolean(false)
        val resultPublished = AtomicBoolean(false)
    }

    private fun OverrideException.localizedText(): LocalizedText =
        messageRes?.let { LocalizedText.resource(it, *formatArgs) }
            ?: LocalizedText.Literal(message.orEmpty())

    private companion object {
        val ISO_PATTERN = Regex("[a-z]{2}")
        const val MAX_ISO = 2
        const val MAX_NAME = 80
        const val SIM_REFRESH_ATTEMPTS = 7
        const val SIM_REFRESH_INTERVAL_MS = 800L
    }
}

private val MCC_MNC_PATTERN = Regex("[0-9]{5,6}")
private const val MAX_MCC_MNC = 6

internal fun isValidMccMnc(value: String): Boolean = MCC_MNC_PATTERN.matches(value)

/** Converts every Unicode decimal digit, including supplementary-plane digits, to ASCII. */
internal fun normalizeMccMncInput(value: String): String = buildString(MAX_MCC_MNC) {
    var offset = 0
    while (offset < value.length && length < MAX_MCC_MNC) {
        val codePoint = value.codePointAt(offset)
        offset += Character.charCount(codePoint)
        if (Character.getType(codePoint) != Character.DECIMAL_DIGIT_NUMBER.toInt()) continue
        val digit = Character.digit(codePoint, 10)
        if (digit in 0..9) append('0' + digit)
    }
}
