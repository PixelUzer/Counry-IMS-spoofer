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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android 14 / 15+ Foreground Service (`specialUse`) launched by [BootRestoreReceiver]
 * upon `ACTION_LOCKED_BOOT_COMPLETED` and `ACTION_BOOT_COMPLETED`.
 *
 * Implements the critical Root Boot Radio Hold:
 * 1. Immediately suspends cellular modem network registration (`cmd phone radio disable`)
 *    before the SIM attaches with its real MCC/MNC.
 * 2. Applies the saved Region Disguise (`resetprop` + `CarrierConfig` + `setCarrierTestOverride`)
 *    AND the saved `carrier-ims-for-pixel` patches (VoLTE, VoWiFi, VoNR, 5G NR).
 * 3. Holds for `bootRestoreDelaySeconds` while RIL and CarrierConfig settle.
 * 4. Releases the radio (`cmd phone radio enable`) so the device registers in the network
 *    for the very first time already under the spoofed region and active IMS.
 */
class BootRestoreService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        val store = OverrideStore(applicationContext)
        if (!store.autoRestoreOnBoot && triggerAction != BootRestoreReceiver.ACTION_AUTO_RESTART_SPOOF) {
            return
        }

        val savedDisguise = store.loadActiveDisguise()
        val savedIms = store.loadPixelImsConfig()
        if (savedDisguise == null && savedIms == null) {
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
            val useRoot = store.privilegeMode != PrivilegeMode.SHIZUKU && rootExecutor.isReady()

            if (useRoot && holdRadioOnBoot) {
                Log.i(TAG, "Holding cellular radio during boot for ${delaySec}s before network registration...")
                rootExecutor.holdRadioDuringBootAndApply(delaySec) {
                    if (savedDisguise != null) {
                        rootExecutor.applyAospPixelSystemProps(
                            subId = savedDisguise.subId,
                            slotIndex = savedDisguise.slotIndex,
                            mccMnc = savedDisguise.mccMnc,
                            countryIso = savedDisguise.countryIso,
                            carrierName = savedDisguise.carrierName,
                        )
                        repository.restoreSavedDisguiseAfterBoot(savedDisguise)
                    }
                    if (savedIms != null) {
                        val targetSubIds = if (savedIms.syncBothSims) {
                            intArrayOf(1, 2)
                        } else {
                            intArrayOf(savedDisguise?.subId ?: 1)
                        }
                        rootExecutor.applyPixelImsFeatures(targetSubIds, savedIms)
                    }
                }
            } else {
                delay(delaySec * 1000L)
                if (savedDisguise != null) {
                    repository.restoreSavedDisguiseAfterBoot(savedDisguise)
                }
                if (savedIms != null && useRoot) {
                    val targetSubIds = if (savedIms.syncBothSims) {
                        intArrayOf(1, 2)
                    } else {
                        intArrayOf(savedDisguise?.subId ?: 1)
                    }
                    rootExecutor.applyPixelImsFeatures(targetSubIds, savedIms)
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
            .setContentText("Восстановление подмены региона и IMS после старта...")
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
