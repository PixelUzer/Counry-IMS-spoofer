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
import android.util.Log
import androidx.core.app.NotificationCompat
import com.riteldevelopment.carriertestoverride.data.InstrumentationHost
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.RootController
import com.riteldevelopment.carriertestoverride.data.RootSuCommandExecutor
import com.riteldevelopment.carriertestoverride.data.ShizukuController
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Direct-Boot-aware Android 14 / 15 / 16 Foreground Service (`foregroundServiceType="specialUse"`,
 * `directBootAware="true"`) launched by [BootRestoreReceiver] upon `LOCKED_BOOT_COMPLETED` and `BOOT_COMPLETED`.
 *
 * Uses `com.github.topjohnwu.libsu:core:6.0.0` (`Shell.getShell().isRoot` and `Shell.cmd(...).exec()`):
 * 1. Reads all saved Dual SIM disguise profiles (SIM 1 + SIM 2, including custom carrier name `operatorName`)
 *    and Pixel IMS settings from [Context.createDeviceProtectedStorageContext].
 * 2. When auto-restore is enabled and Root (`Shell.getShell().isRoot`) is available, holds cellular
 *    network registration (`cmd phone radio disable` / airplane mode hold) for the configured delay timer.
 * 3. Applies all saved SIM 1 and SIM 2 region overrides, custom operator names, and Pixel IMS patches.
 * 4. Re-enables the radio module / network registration so the device attaches with all overrides active.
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

        val delaySec = store.bootRestoreDelaySeconds.coerceIn(3, 600)
        val holdRadioOnBoot = store.bootRadioHoldEnabled
        val rootController = RootController(applicationContext)
        val shizukuController = ShizukuController()
        val host = InstrumentationHost(applicationContext)
        val rootExecutor = RootSuCommandExecutor(applicationContext, rootController)
        val repository = OverrideRepository(shizukuController, host, store, rootController)

        shizukuController.start()
        try {
            val isRootAvailable = runCatching { Shell.getShell().isRoot }.getOrDefault(false) ||
                rootExecutor.isReady()
            val useRoot = store.privilegeMode != PrivilegeMode.SHIZUKU && isRootAvailable

            if (useRoot && holdRadioOnBoot) {
                Log.i(
                    TAG,
                    "Root active (Shell.getShell().isRoot=true): holding radio for ${delaySec}s and restoring ${savedDisguises.size} SIM profile(s)..."
                )
                rootExecutor.holdRadioDuringBootAndApply(delaySec) {
                    applyAllSavedProfiles(
                        store = store,
                        savedDisguises = savedDisguises,
                        savedIms = savedIms,
                        useRoot = true,
                        rootExecutor = rootExecutor,
                        repository = repository,
                    )
                }
            } else {
                delay(delaySec * 1000L)
                applyAllSavedProfiles(
                    store = store,
                    savedDisguises = savedDisguises,
                    savedIms = savedIms,
                    useRoot = useRoot,
                    rootExecutor = rootExecutor,
                    repository = repository,
                )
            }
        } finally {
            shizukuController.stop()
            host.release()
        }

        val intervalMin = store.autoRestartIntervalMinutes
        if (intervalMin > 0) {
            BootRestoreReceiver.schedulePeriodicRestart(applicationContext, intervalMin)
        }
    }

    private suspend fun applyAllSavedProfiles(
        store: OverrideStore,
        savedDisguises: List<OverrideStore.SavedDisguiseConfig>,
        savedIms: com.riteldevelopment.carriertestoverride.data.PixelImsConfig?,
        useRoot: Boolean,
        rootExecutor: RootSuCommandExecutor,
        repository: OverrideRepository,
    ) {
        val now = System.currentTimeMillis()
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
                runCatching {
                    repository.restoreSavedDisguiseAfterBoot(disguise)
                }.onFailure { t ->
                    Log.e(TAG, "Failed restoring disguise for subId=${disguise.subId}", t)
                }
                store.setFlags(
                    subId = disguise.subId,
                    simIdentity = disguise.simIdentity,
                    appCountry = disguise.appCountry,
                )
            }
            store.setOverrideActive(active = true, timestampMillis = now)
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
        }
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Boot Spoof & Radio Hold Service",
                NotificationManager.IMPORTANCE_LOW
            )
            manager?.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Восстановление подмены региона, имени оператора и IMS после старта...")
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
