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
            val nowElapsed = SystemClock.elapsedRealtime()
            // Avoid running a second overlapping Airplane Mode cycle on BOOT_COMPLETED if LOCKED_BOOT_COMPLETED
            // already completed or is currently running during the same boot session.
            if (!bootRunLock.compareAndSet(false, true)) {
                Log.i(TAG, "Boot restore already in progress; skipping duplicate $triggerAction")
                return
            }
            if (lastSuccessfulBootElapsed > 0L && (nowElapsed - lastSuccessfulBootElapsed) < 120_000L) {
                bootRunLock.set(false)
                Log.i(TAG, "Boot restore already succeeded in this boot session; skipping $triggerAction")
                return
            }
        }

        try {
            val dpContext = runCatching {
                if (applicationContext.isDeviceProtectedStorage) applicationContext
                else applicationContext.createDeviceProtectedStorageContext() ?: applicationContext
            }.getOrDefault(applicationContext)

            val store = OverrideStore(dpContext)
            if (!store.autoRestoreOnBoot && triggerAction != BootRestoreReceiver.ACTION_AUTO_RESTART_SPOOF) {
                return
            }

            val savedDisguises = store.loadAllActiveDisguises()
            val savedIms = store.loadPixelImsConfig()
            if (savedDisguises.isEmpty() && savedIms == null) {
                Log.i(TAG, "No saved SIM disguise or Pixel IMS config to restore on $triggerAction")
                return
            }

            val rootController = RootController(applicationContext)
            val shizukuController = ShizukuController()
            val host = InstrumentationHost(applicationContext)
            val rootExecutor = RootSuCommandExecutor(applicationContext, rootController)
            val repository = OverrideRepository(shizukuController, host, store, rootController)

            shizukuController.start()
            try {
                val isRootAvailable = rootExecutor.isReady()
                val useRoot = store.privilegeMode != PrivilegeMode.SHIZUKU && isRootAvailable

                if (useRoot) {
                    Log.i(
                        TAG,
                        "Root active: enabling Airplane Mode (max 30s, early release when ready) for ${savedDisguises.size} SIM profile(s)..."
                    )
                    rootExecutor.holdRadioDuringBootAndApply(MAX_AIRPLANE_HOLD_SECONDS) {
                        awaitSimReadyDuringBoot()
                        val succeeded = applyAllSavedProfiles(
                            store = store,
                            savedDisguises = savedDisguises,
                            savedIms = savedIms,
                            useRoot = true,
                            rootExecutor = rootExecutor,
                            repository = repository,
                        )
                        if (succeeded && isBootEvent) {
                            lastSuccessfulBootElapsed = SystemClock.elapsedRealtime()
                        }
                    }
                } else {
                    val delaySec = store.bootRestoreDelaySeconds.coerceIn(3, 30)
                    delay(delaySec * 1000L)
                    val succeeded = applyAllSavedProfiles(
                        store = store,
                        savedDisguises = savedDisguises,
                        savedIms = savedIms,
                        useRoot = false,
                        rootExecutor = rootExecutor,
                        repository = repository,
                    )
                    if (succeeded && isBootEvent) {
                        lastSuccessfulBootElapsed = SystemClock.elapsedRealtime()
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
     * Waits inside the 30-second Airplane Mode window until the SIM card / Telephony service
     * reports at least one loaded SIM slot (or up to 20s so there is still time to apply the spoof
     * before the 30s hard limit).
     */
    private suspend fun awaitSimReadyDuringBoot() {
        val tm = applicationContext.getSystemService(TelephonyManager::class.java)
        val sm = applicationContext.getSystemService(SubscriptionManager::class.java)
        // Initial brief settle after boot broadcast
        delay(2000L)
        repeat(18) {
            val simLoaded = runCatching {
                val slot0Ready = tm?.getSimState(0) == TelephonyManager.SIM_STATE_READY ||
                    tm?.getSimState(0) == TelephonyManager.SIM_STATE_LOADED
                val slot1Ready = tm?.getSimState(1) == TelephonyManager.SIM_STATE_READY ||
                    tm?.getSimState(1) == TelephonyManager.SIM_STATE_LOADED
                val hasSub = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SubscriptionManager.getSubscriptionId(0) != SubscriptionManager.INVALID_SUBSCRIPTION_ID ||
                        SubscriptionManager.getSubscriptionId(1) != SubscriptionManager.INVALID_SUBSCRIPTION_ID
                } else {
                    @Suppress("DEPRECATION")
                    (sm?.getSubscriptionIds(0)?.isNotEmpty() == true) ||
                        (sm?.getSubscriptionIds(1)?.isNotEmpty() == true)
                }
                (slot0Ready || slot1Ready) && hasSub
            }.getOrDefault(false)
            if (simLoaded) {
                return
            }
            delay(1000L)
        }
    }

    private suspend fun applyAllSavedProfiles(
        store: OverrideStore,
        savedDisguises: List<OverrideStore.SavedDisguiseConfig>,
        savedIms: com.riteldevelopment.carriertestoverride.data.PixelImsConfig?,
        useRoot: Boolean,
        rootExecutor: RootSuCommandExecutor,
        repository: OverrideRepository,
    ): Boolean {
        val now = System.currentTimeMillis()
        var anyApplied = false
        if (savedDisguises.isNotEmpty()) {
            if (useRoot && savedDisguises.size >= 2) {
                val first = savedDisguises.first()
                rootExecutor.applyAospPixelSystemPropsDualSim(
                    mccMnc = first.mccMnc,
                    countryIso = first.countryIso,
                    carrierName = first.carrierName,
                )
            }
            for (disguise in savedDisguises) {
                if (useRoot) {
                    rootExecutor.applyAospPixelSystemProps(
                        subId = disguise.subId,
                        slotIndex = disguise.slotIndex,
                        mccMnc = disguise.mccMnc,
                        countryIso = disguise.countryIso,
                        carrierName = disguise.carrierName,
                    )
                }
                val outcome = runCatching {
                    repository.restoreSavedDisguiseAfterBoot(disguise)
                }.onFailure { t ->
                    Log.e(TAG, "Failed restoring disguise for subId=${disguise.subId}", t)
                }.getOrNull()

                if (outcome != null && !outcome.isError) {
                    anyApplied = true
                    store.setFlags(
                        subId = disguise.subId,
                        simIdentity = disguise.simIdentity,
                        appCountry = disguise.appCountry,
                    )
                } else if (useRoot) {
                    anyApplied = true
                    store.setFlags(
                        subId = disguise.subId,
                        simIdentity = disguise.simIdentity,
                        appCountry = disguise.appCountry,
                    )
                }
            }
            if (anyApplied) {
                store.setOverrideActive(active = true, timestampMillis = now)
            }
        }

        if (savedIms != null && useRoot) {
            val targetSubIds = if (savedIms.syncBothSims) {
                val fromSaved = savedDisguises.map { it.subId }.distinct()
                if (fromSaved.size >= 2) fromSaved.toIntArray() else intArrayOf(1, 2)
            } else {
                intArrayOf(savedDisguises.firstOrNull()?.subId ?: 1)
            }
            val effectiveIms = if (savedIms.customCarrierName.isBlank() && savedDisguises.isNotEmpty()) {
                val primary = savedDisguises.first()
                savedIms.copy(
                    customCarrierName = if (primary.carrierNameOverride) primary.carrierName else "",
                    customCountryIso = if (primary.appCountry) primary.countryIso else "",
                )
            } else {
                savedIms
            }
            rootExecutor.applyPixelImsFeatures(targetSubIds, effectiveIms)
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
            .setContentText("Режим полёта (до 30 сек): применение подмены региона и IMS после запуска...")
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

        private val bootRunLock = AtomicBoolean(false)

        @Volatile
        private var lastSuccessfulBootElapsed: Long = 0L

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
