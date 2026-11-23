package com.riteldevelopment.carriertestoverride

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.riteldevelopment.carriertestoverride.data.InstrumentationHost
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.RootController
import com.riteldevelopment.carriertestoverride.data.RootSuCommandExecutor
import com.riteldevelopment.carriertestoverride.data.ShizukuController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct-Boot-aware Android 14 / 15 / 16 Foreground Service (`foregroundServiceType="specialUse"`,
 * `directBootAware="true"`) launched by [BootRestoreReceiver] upon `LOCKED_BOOT_COMPLETED` and `BOOT_COMPLETED`.
 *
 * Post-reboot flow:
 * 1. Immediately turns on Airplane Mode (up to 30 seconds max).
 * 2. Waits until SIM cards are ready, then applies all saved SIM 1 / SIM 2 region overrides,
 *    custom operator names, and Pixel IMS patches.
 * 3. As soon as the override finishes (early release), or at the 30-second mark if anything fails,
 *    automatically disables Airplane Mode and re-enables network registration so the device is
 *    never left without cellular service.
 */
class BootRestoreService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobLock = Any()
    @Volatile
    private var activeRestoreJob: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AppLogger.init(applicationContext)
        RootController.ensureShellInitialized()
        val triggerAction = intent?.getStringExtra(EXTRA_TRIGGER_ACTION).orEmpty()
        AppLogger.i(TAG, "onStartCommand trigger=$triggerAction bootCompleted=${bootCompletedInSession.get()}")
        startForegroundCompat()

        val now = SystemClock.elapsedRealtime()
        val requestedDeadline = now + SHIZUKU_BOOT_WAIT_MS
        while (true) {
            val current = shizukuWaitDeadlineMs.get()
            if (requestedDeadline <= current || shizukuWaitDeadlineMs.compareAndSet(current, requestedDeadline)) {
                break
            }
        }

        synchronized(jobLock) {
            if (activeRestoreJob?.isActive == true) {
                AppLogger.i(TAG, "BootRestoreService job already active; extended deadline on $triggerAction")
                return START_NOT_STICKY
            }
            activeRestoreJob = serviceScope.launch {
                serviceRunning.set(true)
                try {
                    runBootRestoreSequence(triggerAction)
                } catch (t: Throwable) {
                    AppLogger.e(TAG, "BootRestoreService failed during $triggerAction", t)
                } finally {
                    serviceRunning.set(false)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runBootRestoreSequence(triggerAction: String) {
        val isBootEvent = triggerAction != BootRestoreReceiver.ACTION_AUTO_RESTART_SPOOF &&
            triggerAction != BootRestoreReceiver.ACTION_SHIZUKU_BINDER_READY &&
            triggerAction != BootRestoreReceiver.ACTION_SHIZUKU_RETRY_PULSE &&
            triggerAction != BootRestoreReceiver.ACTION_WATCHDOG_RESTORE
        var rootPostUnlockVerifyOnly = false
        if (isBootEvent) {
            // Prevent running a second Airplane Mode cycle when the user unlocks the phone (BOOT_COMPLETED)
            // if LOCKED_BOOT_COMPLETED already ran during this boot session.
            // However, in Root mode on stock Pixel, the modem can finish a late SIM_STATE_LOADED reload
            // right around unlock — so run a silent post-unlock verification & heal without Airplane Mode!
            if (bootCompletedInSession.get()) {
                val dpCheck = runCatching {
                    if (applicationContext.isDeviceProtectedStorage) applicationContext
                    else applicationContext.createDeviceProtectedStorageContext() ?: applicationContext
                }.getOrDefault(applicationContext)
                val checkStore = OverrideStore(dpCheck)
                if (triggerAction == Intent.ACTION_BOOT_COMPLETED && checkStore.privilegeMode() != PrivilegeMode.SHIZUKU) {
                    val dropped = SpoofWatchdog.detectDroppedReasons(applicationContext, checkStore)
                    if (dropped.isEmpty()) {
                        AppLogger.i(TAG, "Post-unlock Root verification on $triggerAction: all disguises & tweaks intact; skipping")
                        return
                    }
                    AppLogger.w(
                        TAG,
                        "Post-unlock Root verification on $triggerAction detected drift: ${dropped.joinToString("; ")} -> healing without Airplane Mode"
                    )
                    rootPostUnlockVerifyOnly = true
                } else {
                    AppLogger.i(TAG, "Boot restore already completed before unlock in this boot session; skipping $triggerAction")
                    return
                }
            }
            if (!bootRunLock.compareAndSet(false, true)) {
                AppLogger.i(TAG, "Boot restore already in progress; skipping duplicate $triggerAction")
                return
            }
        }

        try {
            val dpContext = runCatching {
                if (applicationContext.isDeviceProtectedStorage) applicationContext
                else applicationContext.createDeviceProtectedStorageContext() ?: applicationContext
            }.getOrDefault(applicationContext)

            val store = OverrideStore(dpContext)
            store.enforceOneUiLockIfNeeded()
            CarrierConfigBridge.setAospTweaksState(
                store.inflateSignalStrength(),
                store.forceLtePlusAggregation(),
                store.honestNetworkAndSignal(),
            )
            if (
                !store.autoRestoreOnBoot &&
                triggerAction != BootRestoreReceiver.ACTION_AUTO_RESTART_SPOOF &&
                triggerAction != BootRestoreReceiver.ACTION_SHIZUKU_BINDER_READY &&
                triggerAction != BootRestoreReceiver.ACTION_SHIZUKU_RETRY_PULSE &&
                triggerAction != BootRestoreReceiver.ACTION_WATCHDOG_RESTORE
            ) {
                AppLogger.i(TAG, "autoRestoreOnBoot=false; skipping $triggerAction")
                return
            }

            val savedDisguises = resolveDisguisesForRestore(store)
            val savedIms = store.loadPixelImsConfig()
            val hasAospTweaks = store.hasAnyAospCarrierTweakEnabled()
            if (savedDisguises.isEmpty() && savedIms == null && !hasAospTweaks) {
                AppLogger.i(TAG, "No saved SIM disguise, AOSP CarrierConfig tweak, or Pixel IMS config to restore on $triggerAction")
                return
            }

            val rootController = RootController(applicationContext)
            val shizukuController = ShizukuController()
            val host = InstrumentationHost(applicationContext)
            val rootExecutor = RootSuCommandExecutor(applicationContext, rootController)
            val shizukuExecutor = com.riteldevelopment.carriertestoverride.data.ShizukuCommandExecutor(
                applicationContext,
                shizukuController,
            )
            val wantShizuku = store.privilegeMode == PrivilegeMode.SHIZUKU
            val isRootAvailable = if (!wantShizuku) {
                rootExecutor.isReady()
            } else {
                false
            }
            val useRoot = !wantShizuku && isRootAvailable
            AppLogger.i(
                TAG,
                "runBootRestoreSequence trigger=$triggerAction useRoot=$useRoot wantShizuku=$wantShizuku disguises=${savedDisguises.size} hasIms=${savedIms != null} inflate5Bars=${store.inflateSignalStrength()} ltePlus=${store.forceLtePlusAggregation()} honestNet=${store.honestNetworkAndSignal()}"
            )
            val repository = OverrideRepository(
                shizukuController,
                host,
                store,
                if (useRoot) rootController else null,
            )

            shizukuController.start()
            try {
                if (useRoot) {
                    if (isBootEvent && !rootPostUnlockVerifyOnly) {
                        AppLogger.i(
                            TAG,
                            "Root active on $triggerAction: enabling Airplane Mode (max 30s) for ${savedDisguises.size} SIM profile(s)..."
                        )
                        var succeeded = false
                        rootExecutor.holdRadioDuringBootAndApply(MAX_AIRPLANE_HOLD_SECONDS) {
                            awaitSimReadyDuringBoot(initialDelayMs = 1000L)
                            succeeded = applyAllSavedProfiles(
                                store = store,
                                savedDisguises = savedDisguises,
                                savedIms = savedIms,
                                useRoot = true,
                                rootExecutor = rootExecutor,
                                shizukuExecutor = shizukuExecutor,
                                repository = repository,
                                syncApns = false,
                            )
                        }
                        // After Airplane Mode is turned off, wait for SIM_STATE_READY (not just cardPresent!)
                        // so Pixel 10's modem finishes SIM_STATE_LOADED and its base CarrierConfig XML load
                        // BEFORE we re-apply CarrierConfig (5 bars / honest net / country) & SIM MCC/MNC.
                        awaitSimReadyForShizuku(maxWaitMs = 12_000L)
                        delay(1500L)
                        val postReleaseApplied = applyAllSavedProfiles(
                            store = store,
                            savedDisguises = savedDisguises,
                            savedIms = savedIms,
                            useRoot = true,
                            rootExecutor = rootExecutor,
                            shizukuExecutor = shizukuExecutor,
                            repository = repository,
                        )
                        // Second settle verification pass: on stock Pixel Android 15/16, a late
                        // CarrierConfigLoader / SIMRecords reload can occur 2-4s after radio attach
                        // and overwrite gsm.sim.operator.numeric or drop 5-bar / honest-network keys.
                        delay(4000L)
                        val lateDrops = SpoofWatchdog.detectDroppedReasons(applicationContext, store)
                        if (lateDrops.isNotEmpty()) {
                            AppLogger.w(
                                TAG,
                                "Root post-boot settle guard detected late drift: ${lateDrops.joinToString("; ")} -> re-applying..."
                            )
                            applyAllSavedProfiles(
                                store = store,
                                savedDisguises = savedDisguises,
                                savedIms = savedIms,
                                useRoot = true,
                                rootExecutor = rootExecutor,
                                shizukuExecutor = shizukuExecutor,
                                repository = repository,
                            )
                        }
                        syncOngoingNotification(store)
                        AppLogger.i(TAG, "Root boot sequence finished:\n${AppLogger.readLiveTelephonySnapshot(applicationContext)}")
                        if (succeeded || postReleaseApplied) {
                            bootCompletedInSession.set(true)
                        }
                    } else {
                        AppLogger.i(TAG, "Root active on $triggerAction (live/watchdog/post-unlock): restoring ${savedDisguises.size} SIM profile(s) without Airplane Mode...")
                        awaitSimReadyForShizuku(maxWaitMs = 4_000L)
                        applyAllSavedProfiles(
                            store = store,
                            savedDisguises = savedDisguises,
                            savedIms = savedIms,
                            useRoot = true,
                            rootExecutor = rootExecutor,
                            shizukuExecutor = shizukuExecutor,
                            repository = repository,
                        )
                        delay(1800L)
                        val postHealDrops = SpoofWatchdog.detectDroppedReasons(applicationContext, store)
                        if (postHealDrops.isNotEmpty()) {
                            AppLogger.w(
                                TAG,
                                "Root live heal verification still sees drift: ${postHealDrops.joinToString("; ")} -> running one confirmation pass"
                            )
                            applyAllSavedProfiles(
                                store = store,
                                savedDisguises = savedDisguises,
                                savedIms = savedIms,
                                useRoot = true,
                                rootExecutor = rootExecutor,
                                shizukuExecutor = shizukuExecutor,
                                repository = repository,
                            )
                        }
                        syncOngoingNotification(store)
                        AppLogger.i(TAG, "Root live restore finished:\n${AppLogger.readLiveTelephonySnapshot(applicationContext)}")
                    }
                } else {
                    // Shizuku mode (Root branch above is completely untouched):
                    // If MainActivity is already visible on screen, OverrideViewModel handles waiting
                    // for Shizuku, pulsing :shizuku_poke, applying the spoof, and minimizing via moveTaskToBack(true).
                    if (MainActivity.isActivityVisible() && !bootCompletedInSession.get()) {
                        Log.i(TAG, "Shizuku mode on $triggerAction: MainActivity is active on screen and handling auto-restore + auto-minimize")
                        return
                    }

                    Log.i(TAG, "Shizuku mode on $triggerAction: checking Shizuku binder & SIM_STATE_READY...")
                    if (!rikka.shizuku.Shizuku.pingBinder()) {
                        runCatching {
                            rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(applicationContext)
                        }
                        if (!bootCompletedInSession.get() && !MainActivity.isActivityVisible()) {
                            MainActivity.launchForShizukuAutoRestore(applicationContext, triggerAction)
                        } else {
                            ShizukuBootstrapActivity.tryLaunch(applicationContext, triggerAction)
                        }
                    }

                    var binderReady = rikka.shizuku.Shizuku.pingBinder()
                    if (!binderReady) {
                        for (step in 0 until 5) {
                            if (MainActivity.isActivityVisible() && !bootCompletedInSession.get()) {
                                Log.i(TAG, "MainActivity opened for Shizuku boot auto-restore; handing off to OverrideViewModel")
                                return
                            }
                            binderReady = rikka.shizuku.Shizuku.pingBinder() ||
                                kotlinx.coroutines.withTimeoutOrNull(450L) {
                                    shizukuController.awaitBinder()
                                    true
                                } == true
                            if (binderReady) break
                            if (step == 2) {
                                ShizukuBootstrapActivity.tryLaunch(applicationContext, triggerAction)
                            }
                        }
                    }
                    shizukuController.refreshStatus()

                    var succeeded = false
                    if (binderReady && rikka.shizuku.Shizuku.pingBinder() && !MainActivity.isActivityVisible()) {
                        updateForegroundText("Shizuku подключён — применение подмены SIM и IMS...")
                        awaitSimReadyForShizuku(maxWaitMs = 8_000L)
                        for (attempt in 1..3) {
                            val latestDisguises = resolveDisguisesForRestore(store).ifEmpty { savedDisguises }
                            succeeded = kotlinx.coroutines.withTimeoutOrNull(25_000L) {
                                applyAllSavedProfiles(
                                    store = store,
                                    savedDisguises = latestDisguises,
                                    savedIms = store.loadPixelImsConfig() ?: savedIms,
                                    useRoot = false,
                                    rootExecutor = rootExecutor,
                                    shizukuExecutor = shizukuExecutor,
                                    repository = repository,
                                )
                            } ?: false
                            if (succeeded) break
                            delay(1000L)
                        }
                    }

                    if (succeeded) {
                        MainActivity.cancelAutoLaunchNotification(applicationContext)
                        BootRestoreReceiver.cancelShizukuRetryPulse(applicationContext)
                        syncOngoingNotification(store)
                        // Guard against late post-boot SIM_STATE_LOADED / CarrierConfigLoader reloads
                        // that can fire 1–4 seconds after initial SIM readiness on non-root phones.
                        for (checkDelayMs in longArrayOf(2000L, 3500L)) {
                            delay(checkDelayMs)
                            val scanned = (com.riteldevelopment.carriertestoverride.data.SimRepository(applicationContext, store).scan()
                                as? com.riteldevelopment.carriertestoverride.data.SimScan.Success)?.sims.orEmpty()
                            val latestDisguises = resolveDisguisesForRestore(store).ifEmpty { savedDisguises }
                            val needsReapply = latestDisguises.isNotEmpty() &&
                                scanned.isNotEmpty() &&
                                latestDisguises.any { d ->
                                    val matchingSim = scanned.firstOrNull { it.slotIndex == d.slotIndex || it.subId == d.subId }
                                    matchingSim != null && !matchingSim.disguised
                                }
                            if (needsReapply) {
                                Log.i(TAG, "Shizuku post-boot settle guard: SIM disguise was reset by late boot reload; re-applying...")
                                runCatching {
                                    applyAllSavedProfiles(
                                        store = store,
                                        savedDisguises = latestDisguises,
                                        savedIms = store.loadPixelImsConfig() ?: savedIms,
                                        useRoot = false,
                                        rootExecutor = rootExecutor,
                                        shizukuExecutor = shizukuExecutor,
                                        repository = repository,
                                    )
                                }
                            }
                            syncOngoingNotification(store)
                        }
                        bootCompletedInSession.set(true)
                    } else if (!bootCompletedInSession.get()) {
                        val attemptNum = shizukuPulseAttempts.incrementAndGet()
                        val nextDelayMs = if (attemptNum <= 45) 5_000L else 12_000L
                        Log.i(TAG, "Shizuku restore pending (pulse #$attemptNum); scheduling next check in ${nextDelayMs}ms")
                        BootRestoreReceiver.scheduleShizukuRetryPulse(applicationContext, nextDelayMs)
                        if (!MainActivity.isActivityVisible()) {
                            MainActivity.launchForShizukuAutoRestore(applicationContext, triggerAction)
                        }
                    }
                }
            } finally {
                shizukuController.stop()
                host.release()
            }

            val intervalMin = store.autoRestartIntervalMinutes
            if (intervalMin > 0) {
                BootRestoreReceiver.schedulePeriodicRestart(applicationContext, intervalMin)
            }
            BootRestoreReceiver.scheduleWatchdogCheck(applicationContext, store.spoofWatchdogEnabled())
        } finally {
            if (isBootEvent) {
                bootRunLock.set(false)
            }
        }
    }

    /**
     * Resolves saved SIM disguises, or builds a fallback from saved editor state if the user
     * configured Shizuku mode without an explicit per-slot entry yet.
     */
    private fun resolveDisguisesForRestore(store: OverrideStore): List<OverrideStore.SavedDisguiseConfig> {
        val active = store.loadAllActiveDisguises()
        if (active.isNotEmpty()) return active
        if (!store.isOverrideActive() && !store.hasSavedEditorState()) return emptyList()
        val preset = com.riteldevelopment.carriertestoverride.ui.RegionPresets.lastUsedOrDefault(store.recentPresetIds())
        val mccMnc = store.editorMccMnc(preset.mccMnc).trim()
        val countryIso = store.editorCountryIso(preset.countryIso).trim()
        val carrierName = store.editorCarrierName(preset.carrier).trim()
        val layers = store.editorLayers()
        if (mccMnc.isBlank() && countryIso.isBlank()) return emptyList()
        val scanned = (com.riteldevelopment.carriertestoverride.data.SimRepository(applicationContext, store).scan()
            as? com.riteldevelopment.carriertestoverride.data.SimScan.Success)?.sims.orEmpty()
        if (scanned.isEmpty()) {
            return listOf(
                OverrideStore.SavedDisguiseConfig(
                    subId = 1,
                    slotIndex = 0,
                    mccMnc = mccMnc,
                    countryIso = countryIso,
                    carrierName = carrierName,
                    presetId = store.editorPresetId(preset.id),
                    simIdentity = layers.simIdentity,
                    appCountry = layers.appCountry,
                    carrierNameOverride = layers.carrierNameOverride,
                )
            )
        }
        return scanned.map { sim ->
            OverrideStore.SavedDisguiseConfig(
                subId = sim.subId,
                slotIndex = sim.slotIndex,
                mccMnc = mccMnc,
                countryIso = countryIso,
                carrierName = carrierName,
                presetId = store.editorPresetId(preset.id),
                simIdentity = layers.simIdentity,
                appCountry = layers.appCountry,
                carrierNameOverride = layers.carrierNameOverride,
            )
        }
    }

    /**
     * Nudges ActivityManagerService to fire `IProcessObserver.onForegroundServicesChanged` so
     * `shizuku_server`'s `BinderSender` notices our background service and sends its binder
     * without waiting for `MainActivity` to be opened.
     */
    private suspend fun nudgeForegroundServiceForShizuku() {
        runCatching {
            stopForeground(STOP_FOREGROUND_DETACH)
            delay(50L)
            startForegroundCompat()
        }
    }

    /**
     * In Shizuku mode (where radio is ON), `PhoneInterfaceManager.setCarrierTestOverride` requires
     * `phone.getIccRecords() != null`, which is only true once the SIM reaches `SIM_STATE_READY`.
     */
    private suspend fun awaitSimReadyForShizuku(maxWaitMs: Long = 6_000L) {
        val tm = applicationContext.getSystemService(TelephonyManager::class.java)
        val sm = applicationContext.getSystemService(SubscriptionManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + maxWaitMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val ready = runCatching {
                val s0 = tm?.getSimState(0) ?: TelephonyManager.SIM_STATE_UNKNOWN
                val s1 = tm?.getSimState(1) ?: TelephonyManager.SIM_STATE_UNKNOWN
                val simReady = s0 == TelephonyManager.SIM_STATE_READY || s1 == TelephonyManager.SIM_STATE_READY
                val hasSub = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SubscriptionManager.getSubscriptionId(0) != SubscriptionManager.INVALID_SUBSCRIPTION_ID ||
                        SubscriptionManager.getSubscriptionId(1) != SubscriptionManager.INVALID_SUBSCRIPTION_ID
                } else {
                    @Suppress("DEPRECATION")
                    (sm?.getSubscriptionIds(0)?.isNotEmpty() == true) ||
                        (sm?.getSubscriptionIds(1)?.isNotEmpty() == true)
                }
                simReady && hasSub
            }.getOrDefault(false)
            if (ready) return
            delay(250L)
        }
    }

    private fun syncOngoingNotification(store: OverrideStore) {
        runCatching {
            val scan = com.riteldevelopment.carriertestoverride.data.SimRepository(applicationContext, store).scan()
            if (scan is com.riteldevelopment.carriertestoverride.data.SimScan.Success) {
                com.riteldevelopment.carriertestoverride.data.OverrideNotifier(applicationContext).sync(scan.sims)
            }
        }
    }

    /**
     * Waits until SubscriptionManager reports a valid subscription ID (up to 10s max).
     * Note: while Airplane Mode is ON, `getSimState` can remain `SIM_STATE_NOT_READY`
     * because the radio is powered down, so we check `hasSub && simPresent` rather than requiring
     * `SIM_STATE_READY`.
     */
    private suspend fun awaitSimReadyDuringBoot(initialDelayMs: Long = 500L) {
        val tm = applicationContext.getSystemService(TelephonyManager::class.java)
        val sm = applicationContext.getSystemService(SubscriptionManager::class.java)
        if (initialDelayMs > 0L) {
            delay(initialDelayMs)
        }
        repeat(20) {
            val simPresent = runCatching {
                val s0 = tm?.getSimState(0) ?: TelephonyManager.SIM_STATE_UNKNOWN
                val s1 = tm?.getSimState(1) ?: TelephonyManager.SIM_STATE_UNKNOWN
                val cardPresent = (s0 != TelephonyManager.SIM_STATE_UNKNOWN && s0 != TelephonyManager.SIM_STATE_ABSENT) ||
                    (s1 != TelephonyManager.SIM_STATE_UNKNOWN && s1 != TelephonyManager.SIM_STATE_ABSENT)
                val hasSub = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SubscriptionManager.getSubscriptionId(0) != SubscriptionManager.INVALID_SUBSCRIPTION_ID ||
                        SubscriptionManager.getSubscriptionId(1) != SubscriptionManager.INVALID_SUBSCRIPTION_ID
                } else {
                    @Suppress("DEPRECATION")
                    (sm?.getSubscriptionIds(0)?.isNotEmpty() == true) ||
                        (sm?.getSubscriptionIds(1)?.isNotEmpty() == true)
                }
                cardPresent && hasSub
            }.getOrDefault(false)
            if (simPresent) {
                return
            }
            delay(350L)
        }
    }

    private suspend fun applyAllSavedProfiles(
        store: OverrideStore,
        savedDisguises: List<OverrideStore.SavedDisguiseConfig>,
        savedIms: com.riteldevelopment.carriertestoverride.data.PixelImsConfig?,
        useRoot: Boolean,
        rootExecutor: RootSuCommandExecutor,
        shizukuExecutor: com.riteldevelopment.carriertestoverride.data.ShizukuCommandExecutor,
        repository: OverrideRepository,
        syncApns: Boolean = true,
    ): Boolean {
        val now = System.currentTimeMillis()
        var anyApplied = false
        val currentSims = (com.riteldevelopment.carriertestoverride.data.SimRepository(applicationContext, store).scan()
            as? com.riteldevelopment.carriertestoverride.data.SimScan.Success)?.sims.orEmpty()

        if (!useRoot && savedDisguises.isNotEmpty() && currentSims.none { it.isReady }) {
            // In Shizuku mode, IccRecords is null until at least one SIM reaches SIM_STATE_READY
            return false
        }

        CarrierConfigBridge.setAospTweaksState(
            store.inflateSignalStrength(),
            store.forceLtePlusAggregation(),
            store.honestNetworkAndSignal(),
        )

        val preserveApnRoot = useRoot && syncApns && store.preserveApnMode()
        var effectiveDisguises: List<OverrideStore.SavedDisguiseConfig> = emptyList()
        val coveredByDisguiseCarrierConfig = mutableSetOf<Int>()

        // Capture each SIM's real original MCC/MNC independently before spoofing if not yet recorded
        for (sim in currentSims) {
            if (!sim.disguised && sim.realOperatorNumeric.matches(Regex("[0-9]{5,6}"))) {
                store.captureSimSnapshot(sim.subId, sim.realOperatorNumeric, sim.realOperatorName)
                store.captureSlotOriginalMccMnc(sim.slotIndex, sim.realOperatorNumeric)
                val realCountry = com.riteldevelopment.carriertestoverride.data.countryIsoForMccMnc(sim.realOperatorNumeric)
                    .ifEmpty { sim.realCountryIso }
                store.captureCountrySnapshot(sim.subId, realCountry)
            }
        }

        if (savedDisguises.isNotEmpty()) {
            effectiveDisguises = savedDisguises.map { disguise ->
                val matchedSim = currentSims.firstOrNull { it.slotIndex == disguise.slotIndex }
                    ?: currentSims.firstOrNull { it.subId == disguise.subId }
                if (matchedSim != null && matchedSim.subId != disguise.subId) {
                    disguise.copy(subId = matchedSim.subId)
                } else {
                    disguise
                }
            }

            // Root-only APN preservation MUST run BEFORE CarrierConfig + setCarrierTestOverride +
            // Pixel IMS overrides! Modifying content://telephony/carriers triggers multiple
            // CARRIER_CONFIG_CHANGED & SUBSCRIPTIONS_CHANGED broadcasts on Pixel Android 15-17,
            // which otherwise wipe transient CarrierConfig overrides (sim_country_iso_override)
            // and break Google Wallet. Running idempotent per-SIM APN sync FIRST lets TelephonyProvider
            // settle before the final spoofing + CarrierConfig pass lands cleanly on top.
            if (preserveApnRoot && effectiveDisguises.isNotEmpty()) {
                var anyApnMutated = false
                for (d in effectiveDisguises) {
                    if (!d.simIdentity || !d.mccMnc.matches(Regex("[0-9]{5,6}"))) continue
                    val matchedSim = currentSims.firstOrNull { it.subId == d.subId }
                        ?: currentSims.firstOrNull { it.slotIndex == d.slotIndex }
                    val originalMccMnc = resolveOriginalMccMncForSim(
                        store = store,
                        subId = d.subId,
                        slotIndex = d.slotIndex,
                        sim = matchedSim,
                        spoofedMccMnc = d.mccMnc,
                    )
                    if (originalMccMnc != null) {
                        val out = runCatching {
                            rootExecutor.syncOriginalApnsForSpoofedSim(
                                subId = d.subId,
                                slotIndex = d.slotIndex,
                                originalMccMnc = originalMccMnc,
                                spoofedMccMnc = d.mccMnc,
                            )
                        }.onFailure { t ->
                            AppLogger.w(TAG, "Root APN sync failed for slot=${d.slotIndex} subId=${d.subId}", t)
                        }.getOrNull()
                        if (out != null && out.contains("APN_SYNC_OK")) {
                            anyApnMutated = true
                        }
                    } else {
                        AppLogger.w(
                            TAG,
                            "Root APN sync skipped for slot=${d.slotIndex} subId=${d.subId}: original MCC/MNC unknown (never borrows other slot)"
                        )
                    }
                }
                if (anyApnMutated) {
                    // Let TelephonyProvider finish emitting CARRIER_CONFIG_CHANGED before we write
                    // CarrierConfig + setCarrierTestOverride on top.
                    delay(1000L)
                }
            }

            if (useRoot && effectiveDisguises.size >= 2) {
                val first = effectiveDisguises.first()
                if (effectiveDisguises.all { it.mccMnc == first.mccMnc && it.countryIso == first.countryIso }) {
                    rootExecutor.applyAospPixelSystemPropsDualSim(
                        mccMnc = first.mccMnc,
                        countryIso = first.countryIso,
                        carrierName = first.carrierName,
                    )
                }
            }
            try {
                runCatching { repository.fastPreMaskSimIdentity(effectiveDisguises) }

                for (effectiveDisguise in effectiveDisguises) {
                    if (useRoot) {
                        rootExecutor.applyAospPixelSystemProps(
                            subId = effectiveDisguise.subId,
                            slotIndex = effectiveDisguise.slotIndex,
                            mccMnc = effectiveDisguise.mccMnc,
                            countryIso = effectiveDisguise.countryIso,
                            carrierName = effectiveDisguise.carrierName,
                        )
                    }
                    val outcome = runCatching {
                        repository.restoreSavedDisguiseAfterBoot(effectiveDisguise)
                    }.onFailure { t ->
                        AppLogger.e(TAG, "Failed restoring disguise for subId=${effectiveDisguise.subId}", t)
                    }.getOrNull()

                    if (outcome != null && !outcome.isError) {
                        anyApplied = true
                        if (effectiveDisguise.appCountry && !outcome.countryLayerFailed) {
                            coveredByDisguiseCarrierConfig.add(effectiveDisguise.subId)
                        }
                        store.setFlags(
                            subId = effectiveDisguise.subId,
                            simIdentity = effectiveDisguise.simIdentity,
                            appCountry = effectiveDisguise.appCountry,
                        )
                        store.saveDisguiseConfig(effectiveDisguise)
                    } else if (useRoot) {
                        anyApplied = true
                        store.setFlags(
                            subId = effectiveDisguise.subId,
                            simIdentity = effectiveDisguise.simIdentity,
                            appCountry = effectiveDisguise.appCountry,
                        )
                    }
                }
            } finally {
                if (!useRoot && anyApplied) {
                    runCatching { repository.fastPreMaskSimIdentity(effectiveDisguises) }
                    val primaryIso = effectiveDisguises.firstOrNull()?.countryIso.orEmpty()
                    runCatching { repository.refreshGoogleServicesAfterBootSpoof(primaryIso) }
                }
            }

            if (!useRoot && anyApplied) {
                // Poll up to ~2.4s for TelephonyManager / SIMRecords to reflect the spoofed MCC/MNC
                // asynchronously (mirrors OverrideViewModel.refreshSimsUntilSettled) without resetting anyApplied.
                for (poll in 0 until 7) {
                    delay(350L)
                    val postScan = (com.riteldevelopment.carriertestoverride.data.SimRepository(applicationContext, store).scan()
                        as? com.riteldevelopment.carriertestoverride.data.SimScan.Success)?.sims.orEmpty()
                    val matchingDisguises = effectiveDisguises.filter { d ->
                        postScan.any { it.subId == d.subId || it.slotIndex == d.slotIndex }
                    }
                    val verified = matchingDisguises.isNotEmpty() && matchingDisguises.all { d ->
                        val sim = postScan.firstOrNull { it.subId == d.subId || it.slotIndex == d.slotIndex }
                        if (sim == null) {
                            true
                        } else if (d.simIdentity && d.mccMnc.isNotBlank()) {
                            sim.operatorNumeric.equals(d.mccMnc, ignoreCase = true) || sim.disguised
                        } else {
                            sim.disguised
                        }
                    }
                    if (verified) break
                    if (poll == 2) {
                        runCatching { repository.fastPreMaskSimIdentity(effectiveDisguises) }
                    }
                }
            }

            if (anyApplied) {
                store.setOverrideActive(active = true, timestampMillis = now)
            }
        }

        // Apply AOSP CarrierConfig switches (5 signal bars inflate_signal_strength_bool, forced LTE+,
        // and honest network & signal indicator) for any active SIMs that were NOT already written
        // inside restoreSavedDisguiseAfterBoot above, preventing redundant or racing CarrierConfig reloads.
        val remainingSimsForTweaks = currentSims.filterNot { it.subId in coveredByDisguiseCarrierConfig }
        if (store.hasAnyAospCarrierTweakEnabled() && remainingSimsForTweaks.isNotEmpty() && (savedDisguises.isEmpty() || anyApplied)) {
            val outcome = runCatching {
                repository.applyAospCarrierTweaks(
                    sims = remainingSimsForTweaks,
                    inflateSignalStrength = store.inflateSignalStrength(),
                    forceLtePlusAggregation = store.forceLtePlusAggregation(),
                    honestNetworkAndSignal = store.honestNetworkAndSignal(),
                )
            }.onFailure { t ->
                AppLogger.w(TAG, "applyAospCarrierTweaks failed", t)
            }.getOrNull()
            if (outcome != null && !outcome.isError) {
                anyApplied = true
            }
        }

        if (savedIms != null && (savedDisguises.isEmpty() || anyApplied)) {
            val targetSubIds = if (savedIms.syncBothSims) {
                val fromCurrent = currentSims.map { it.subId }.distinct()
                val fromSaved = effectiveDisguises.ifEmpty { savedDisguises }.map { it.subId }.distinct()
                when {
                    fromCurrent.size >= 2 -> fromCurrent.toIntArray()
                    fromSaved.size >= 2 -> fromSaved.toIntArray()
                    else -> intArrayOf(1, 2)
                }
            } else {
                intArrayOf(currentSims.firstOrNull()?.subId ?: effectiveDisguises.firstOrNull()?.subId ?: savedDisguises.firstOrNull()?.subId ?: 1)
            }
            val disguisesRef = effectiveDisguises.ifEmpty { savedDisguises }
            val hasPerSubDisguiseDiff = disguisesRef.size >= 2 &&
                disguisesRef.map { "${it.countryIso}:${it.carrierName}:${it.carrierNameOverride}" }.distinct().size > 1
            if (hasPerSubDisguiseDiff) {
                for (subId in targetSubIds) {
                    val d = disguisesRef.firstOrNull { it.subId == subId } ?: disguisesRef.firstOrNull()
                    val perSubIms = savedIms.copy(
                        inflateSignalStrength = store.inflateSignalStrength(),
                        forceLtePlusAggregation = store.forceLtePlusAggregation(),
                        honestNetworkAndSignal = store.honestNetworkAndSignal(),
                        customCarrierName = if (savedIms.customCarrierName.isBlank() && d != null && d.carrierNameOverride) d.carrierName else savedIms.customCarrierName,
                        customCountryIso = if (savedIms.customCountryIso.isBlank() && d != null && d.appCountry) d.countryIso else savedIms.customCountryIso,
                    )
                    if (useRoot) {
                        rootExecutor.applyPixelImsFeatures(intArrayOf(subId), perSubIms)
                    } else {
                        runCatching { shizukuExecutor.applyPixelImsFeatures(intArrayOf(subId), perSubIms) }
                    }
                }
            } else {
                val primary = disguisesRef.firstOrNull()
                val effectiveIms = savedIms.copy(
                    inflateSignalStrength = store.inflateSignalStrength(),
                    forceLtePlusAggregation = store.forceLtePlusAggregation(),
                    honestNetworkAndSignal = store.honestNetworkAndSignal(),
                    customCarrierName = if (savedIms.customCarrierName.isBlank() && primary != null && primary.carrierNameOverride) {
                        primary.carrierName
                    } else {
                        savedIms.customCarrierName
                    },
                    customCountryIso = if (savedIms.customCountryIso.isBlank() && primary != null && primary.appCountry) {
                        primary.countryIso
                    } else {
                        savedIms.customCountryIso
                    },
                )
                if (useRoot) {
                    rootExecutor.applyPixelImsFeatures(targetSubIds, effectiveIms)
                } else {
                    runCatching { shizukuExecutor.applyPixelImsFeatures(targetSubIds, effectiveIms) }
                }
            }
            store.setImsActive(active = true, timestampMillis = now)
            anyApplied = true
        }

        // CRITICAL: Re-assert SIM MCC/MNC identity AFTER all CarrierConfig tweaks and Pixel IMS
        // overrides have completed so CarrierConfig reloads never leave the real MCC/MNC exposed.
        if (effectiveDisguises.isNotEmpty() && anyApplied) {
            runCatching { repository.fastPreMaskSimIdentity(effectiveDisguises) }
            if (useRoot) {
                if (effectiveDisguises.size >= 2 &&
                    effectiveDisguises.all { it.mccMnc == effectiveDisguises.first().mccMnc && it.countryIso == effectiveDisguises.first().countryIso }
                ) {
                    val first = effectiveDisguises.first()
                    rootExecutor.applyAospPixelSystemPropsDualSim(
                        mccMnc = first.mccMnc,
                        countryIso = first.countryIso,
                        carrierName = first.carrierName,
                    )
                } else {
                    for (d in effectiveDisguises) {
                        if (!d.simIdentity) continue
                        rootExecutor.applyAospPixelSystemProps(
                            subId = d.subId,
                            slotIndex = d.slotIndex,
                            mccMnc = d.mccMnc,
                            countryIso = d.countryIso,
                            carrierName = d.carrierName,
                        )
                    }
                }
            }
        }

        return anyApplied
    }

    /**
     * Resolves ONE specific SIM's original (unspoofed) MCC/MNC strictly from that SIM's own
     * snapshot, per-slot backup snapshot, unspoofed SIM record, or live cell-tower networkOperator
     * for that exact subId/slot — NEVER borrowing slot 0's operator for slot 1 or vice versa.
     */
    private fun resolveOriginalMccMncForSim(
        store: OverrideStore,
        subId: Int,
        slotIndex: Int,
        sim: com.riteldevelopment.carriertestoverride.data.SimInfo?,
        spoofedMccMnc: String,
    ): String? {
        val validRegex = Regex("[0-9]{5,6}")
        fun accept(candidate: String?): String? {
            val v = candidate?.trim().orEmpty()
            return if (v.matches(validRegex) && !v.equals(spoofedMccMnc, ignoreCase = true)) v else null
        }

        accept(store.snapshot(subId).mccMnc)?.let { return it }
        accept(store.slotOriginalMccMnc(slotIndex))?.let { return it }
        if (sim != null && !sim.disguised) {
            accept(sim.realOperatorNumeric)?.let { return it }
        }
        val tm = getSystemService(android.telephony.TelephonyManager::class.java)
        val subNetOp = runCatching {
            tm?.createForSubscriptionId(subId)?.networkOperator
        }.getOrNull()
        accept(subNetOp)?.let { return it }

        val slotNetProp = runCatching {
            val sp = Class.forName("android.os.SystemProperties")
            val get = sp.getMethod("get", String::class.java, String::class.java)
            val raw = (get.invoke(null, "gsm.operator.numeric", "") as? String).orEmpty().trim()
            val parts = raw.split(",")
            parts.getOrNull(slotIndex)?.trim()
        }.getOrNull()
        return accept(slotNetProp)
    }

    private fun buildForegroundNotification(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Boot Spoof & Airplane Mode Service",
                NotificationManager.IMPORTANCE_LOW
            )
            manager?.createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    private fun updateForegroundText(text: String) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, buildForegroundNotification(text))
        }
    }

    private fun startForegroundCompat() {
        val notification = buildForegroundNotification(
            "Автовосстановление подмены региона и IMS после запуска..."
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BootRestoreService"
        private const val CHANNEL_ID = "boot_restore_fg_channel"
        private const val NOTIFICATION_ID = 4201
        private const val EXTRA_TRIGGER_ACTION = "extra_trigger_action"
        private const val MAX_AIRPLANE_HOLD_SECONDS = 30
        private const val SHIZUKU_BOOT_WAIT_MS = 120_000L

        private val bootRunLock = AtomicBoolean(false)
        private val bootCompletedInSession = AtomicBoolean(false)
        private val serviceRunning = AtomicBoolean(false)
        private val shizukuWaitDeadlineMs = java.util.concurrent.atomic.AtomicLong(0L)
        private val shizukuPulseAttempts = java.util.concurrent.atomic.AtomicInteger(0)

        fun isRunning(): Boolean = serviceRunning.get()

        fun isBootCompletedInSession(): Boolean = bootCompletedInSession.get()

        fun markBootCompletedInSession() {
            bootCompletedInSession.set(true)
        }

        fun start(context: Context, triggerAction: String) {
            val intent = Intent(context, BootRestoreService::class.java).apply {
                putExtra(EXTRA_TRIGGER_ACTION, triggerAction)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
