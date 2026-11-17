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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        RootController.ensureShellInitialized()
        val triggerAction = intent?.getStringExtra(EXTRA_TRIGGER_ACTION).orEmpty()
        startForegroundCompat()

        serviceScope.launch {
            try {
                runBootRestoreSequence(triggerAction)
            } catch (t: Throwable) {
                Log.e(TAG, "BootRestoreService failed during $triggerAction", t)
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runBootRestoreSequence(triggerAction: String) {
        val isBootEvent = triggerAction != BootRestoreReceiver.ACTION_AUTO_RESTART_SPOOF
        if (isBootEvent) {
            // Prevent running a second Airplane Mode cycle when the user unlocks the phone (BOOT_COMPLETED)
            // if LOCKED_BOOT_COMPLETED already ran (or is running) during this boot session.
            if (bootCompletedInSession.get()) {
                Log.i(TAG, "Boot restore already completed before unlock in this boot session; skipping $triggerAction")
                return
            }
            if (!bootRunLock.compareAndSet(false, true)) {
                Log.i(TAG, "Boot restore already in progress; skipping duplicate $triggerAction")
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
            if (!store.autoRestoreOnBoot && triggerAction != BootRestoreReceiver.ACTION_AUTO_RESTART_SPOOF) {
                return
            }

            val savedDisguises = store.loadAllActiveDisguises()
            val savedIms = store.loadPixelImsConfig()
            val hasAospTweaks = store.hasAnyAospCarrierTweakEnabled()
            if (savedDisguises.isEmpty() && savedIms == null && !hasAospTweaks) {
                Log.i(TAG, "No saved SIM disguise, AOSP CarrierConfig tweak, or Pixel IMS config to restore on $triggerAction")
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
            val repository = OverrideRepository(shizukuController, host, store, rootController)

            shizukuController.start()
            try {
                val wantShizuku = store.privilegeMode == PrivilegeMode.SHIZUKU
                val isRootAvailable = if (!wantShizuku) {
                    rootExecutor.isReady()
                } else {
                    false
                }
                val useRoot = !wantShizuku && isRootAvailable

                if (useRoot) {
                    Log.i(
                        TAG,
                        "Root active on $triggerAction (before unlock): enabling Airplane Mode (max 30s) for ${savedDisguises.size} SIM profile(s)..."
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
                        )
                    }
                    // After Airplane Mode is turned off and the modem powers up the SIM into SIM_STATE_LOADED,
                    // CarrierConfigLoader reloads the base carrier XML. Re-assert the CarrierConfig overrides
                    // (including 5 signal bars inflate_signal_strength_bool, LTE+, and honest indicator)
                    // once the SIM has settled so the 5-bar signal scale never resets after boot.
                    delay(2000L)
                    awaitSimReadyDuringBoot(initialDelayMs = 250L)
                    val postReleaseApplied = applyAllSavedProfiles(
                        store = store,
                        savedDisguises = savedDisguises,
                        savedIms = savedIms,
                        useRoot = true,
                        rootExecutor = rootExecutor,
                        shizukuExecutor = shizukuExecutor,
                        repository = repository,
                    )
                    if ((succeeded || postReleaseApplied) && isBootEvent) {
                        bootCompletedInSession.set(true)
                    }
                } else {
                    // Shizuku mode: do NOT sleep blindly for 15s while Google Play Services reads the Russian SIM!
                    // Instead, wait up to 30s max for Shizuku binder, proceeding the very millisecond it connects,
                    // and retry inside the startup window until the spoof lands.
                    Log.i(TAG, "Shizuku mode on $triggerAction: awaiting Shizuku binder & SIM readiness with zero artificial delay...")
                    awaitSimReadyDuringBoot(initialDelayMs = 150L)
                    val maxWaitMs = if (isBootEvent) 30_000L else 15_000L
                    val deadline = SystemClock.elapsedRealtime() + maxWaitMs
                    var succeeded = false
                    while (SystemClock.elapsedRealtime() < deadline && !succeeded) {
                        val binderReady = kotlinx.coroutines.withTimeoutOrNull(
                            (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1000L)
                        ) {
                            shizukuController.awaitBinder()
                            true
                        } == true
                        shizukuController.refreshStatus()
                        if (binderReady) {
                            succeeded = kotlinx.coroutines.withTimeoutOrNull(25_000L) {
                                applyAllSavedProfiles(
                                    store = store,
                                    savedDisguises = savedDisguises,
                                    savedIms = savedIms,
                                    useRoot = false,
                                    rootExecutor = rootExecutor,
                                    shizukuExecutor = shizukuExecutor,
                                    repository = repository,
                                )
                            } ?: false
                        }
                        if (!succeeded && SystemClock.elapsedRealtime() < deadline) {
                            delay(400L)
                        }
                    }
                    if (succeeded && isBootEvent) {
                        bootCompletedInSession.set(true)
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
        } finally {
            if (isBootEvent) {
                bootRunLock.set(false)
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
    ): Boolean {
        val now = System.currentTimeMillis()
        var anyApplied = false
        val currentSims = (com.riteldevelopment.carriertestoverride.data.SimRepository(applicationContext, store).scan()
            as? com.riteldevelopment.carriertestoverride.data.SimScan.Success)?.sims.orEmpty()

        CarrierConfigBridge.setAospTweaksState(
            store.inflateSignalStrength(),
            store.forceLtePlusAggregation(),
            store.honestNetworkAndSignal(),
        )

        if (savedDisguises.isNotEmpty()) {
            val effectiveDisguises = savedDisguises.map { disguise ->
                val matchedSim = currentSims.firstOrNull { it.slotIndex == disguise.slotIndex }
                    ?: currentSims.firstOrNull { it.subId == disguise.subId }
                if (matchedSim != null && matchedSim.subId != disguise.subId) {
                    disguise.copy(subId = matchedSim.subId)
                } else {
                    disguise
                }
            }
            if (useRoot && effectiveDisguises.size >= 2) {
                val first = effectiveDisguises.first()
                rootExecutor.applyAospPixelSystemPropsDualSim(
                    mccMnc = first.mccMnc,
                    countryIso = first.countryIso,
                    carrierName = first.carrierName,
                )
            }
            // Fast pre-mask SIM identity (<10ms) across all SIMs before running CarrierConfig instrumentation
            if (!useRoot) {
                runCatching { repository.setAirplaneModeViaService(true) }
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
                        Log.e(TAG, "Failed restoring disguise for subId=${effectiveDisguise.subId}", t)
                    }.getOrNull()

                    if (outcome != null && !outcome.isError) {
                        anyApplied = true
                        store.setFlags(
                            subId = effectiveDisguise.subId,
                            simIdentity = effectiveDisguise.simIdentity,
                            appCountry = effectiveDisguise.appCountry,
                        )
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
                if (!useRoot) {
                    val primaryIso = effectiveDisguises.firstOrNull()?.countryIso.orEmpty()
                    runCatching { repository.refreshGoogleServicesAfterBootSpoof(primaryIso) }
                    runCatching { repository.setAirplaneModeViaService(false) }
                    runCatching { repository.fastPreMaskSimIdentity(effectiveDisguises) }
                }
            }
            if (anyApplied) {
                store.setOverrideActive(active = true, timestampMillis = now)
            }
        }

        // Always ensure AOSP CarrierConfig switches (including 5 signal bars inflate_signal_strength_bool,
        // forced LTE+, and honest network & signal indicator) are applied on boot across all active SIMs
        // so the 5-bar signal scale in Network Settings & Status Bar is always active after reboot.
        if (store.hasAnyAospCarrierTweakEnabled() && currentSims.isNotEmpty()) {
            val outcome = runCatching {
                repository.applyAospCarrierTweaks(
                    sims = currentSims,
                    inflateSignalStrength = store.inflateSignalStrength(),
                    forceLtePlusAggregation = store.forceLtePlusAggregation(),
                    honestNetworkAndSignal = store.honestNetworkAndSignal(),
                )
            }.getOrNull()
            if (outcome != null && !outcome.isError) {
                anyApplied = true
            }
        }

        if (savedIms != null) {
            val targetSubIds = if (savedIms.syncBothSims) {
                val fromCurrent = currentSims.map { it.subId }.distinct()
                val fromSaved = savedDisguises.map { it.subId }.distinct()
                when {
                    fromCurrent.size >= 2 -> fromCurrent.toIntArray()
                    fromSaved.size >= 2 -> fromSaved.toIntArray()
                    else -> intArrayOf(1, 2)
                }
            } else {
                intArrayOf(currentSims.firstOrNull()?.subId ?: savedDisguises.firstOrNull()?.subId ?: 1)
            }
            val effectiveIms = savedIms.copy(
                inflateSignalStrength = store.inflateSignalStrength(),
                forceLtePlusAggregation = store.forceLtePlusAggregation(),
                honestNetworkAndSignal = store.honestNetworkAndSignal(),
                customCarrierName = if (savedIms.customCarrierName.isBlank() && savedDisguises.isNotEmpty()) {
                    val primary = savedDisguises.first()
                    if (primary.carrierNameOverride) primary.carrierName else ""
                } else {
                    savedIms.customCarrierName
                },
                customCountryIso = if (savedIms.customCountryIso.isBlank() && savedDisguises.isNotEmpty()) {
                    val primary = savedDisguises.first()
                    if (primary.appCountry) primary.countryIso else ""
                } else {
                    savedIms.customCountryIso
                },
            )
            if (useRoot) {
                rootExecutor.applyPixelImsFeatures(targetSubIds, effectiveIms)
            } else {
                runCatching { shizukuExecutor.applyPixelImsFeatures(targetSubIds, effectiveIms) }
            }
            store.setImsActive(active = true, timestampMillis = now)
            anyApplied = true
        }

        return anyApplied
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Boot Spoof & Airplane Mode Service",
                NotificationManager.IMPORTANCE_LOW
            )
            manager?.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Автовосстановление подмены региона и IMS после запуска...")
            .setOngoing(true)
            .build()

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
        private const val SHIZUKU_STARTUP_DELAY_SECONDS = 15

        private val bootRunLock = AtomicBoolean(false)
        private val bootCompletedInSession = AtomicBoolean(false)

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
