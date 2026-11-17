package com.riteldevelopment.carriertestoverride

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.RootController

/**
 * Direct-Boot-aware BroadcastReceiver (`android:directBootAware="true"`) listening for
 * `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, `QUICKBOOT_POWERON`, and periodic auto-restart
 * alarms (`ACTION_AUTO_RESTART_SPOOF`).
 *
 * Reads [OverrideStore] from [Context.createDeviceProtectedStorageContext] and launches
 * [BootRestoreService] as an Android 14/15/16 `specialUse` Foreground Service.
 */
class BootRestoreReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isBootEvent = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        val isPeriodicRestart = action == ACTION_AUTO_RESTART_SPOOF ||
            action == ACTION_SHIZUKU_BINDER_READY ||
            action == ACTION_WATCHDOG_RESTORE
        val isWatchdogProbe = action == ACTION_WATCHDOG_CHECK ||
            action == android.telephony.CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED

        if (!isBootEvent && !isPeriodicRestart && !isWatchdogProbe) return

        RootController.ensureShellInitialized()
        val dpContext = runCatching {
            if (context.isDeviceProtectedStorage) context
            else context.createDeviceProtectedStorageContext() ?: context
        }.getOrDefault(context)

        val store = OverrideStore(dpContext)
        if (store.spoofWatchdogEnabled()) {
            scheduleWatchdogCheck(dpContext, true)
        }

        if (isWatchdogProbe) {
            if (!store.spoofWatchdogEnabled()) return
            if (action == android.telephony.CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED) {
                SpoofWatchdog.scheduleDebouncedCheck(dpContext, "manifest_carrier_config_changed")
            } else {
                SpoofWatchdog.checkAndHealIfNeeded(dpContext, "alarm_watchdog_check")
            }
            return
        }

        if (isBootEvent && !store.autoRestoreOnBoot) {
            Log.i(TAG, "Auto-restore on boot is disabled; skipping $action")
            return
        }
        if (
            !store.isOverrideActive() &&
            store.loadAllActiveDisguises().isEmpty() &&
            !store.hasSavedEditorState() &&
            store.loadPixelImsConfig() == null &&
            !store.hasAnyAospCarrierTweakEnabled()
        ) {
            Log.i(TAG, "No active disguise or CarrierConfig tweak saved; skipping $action")
            return
        }

        Log.i(TAG, "Received $action -> starting BootRestoreService")
        BootRestoreService.start(dpContext, action)
    }

    companion object {
        private const val TAG = "BootRestoreReceiver"
        const val ACTION_AUTO_RESTART_SPOOF =
            "com.ritelt.regionoverride.action.AUTO_RESTART_SPOOF"
        const val ACTION_SHIZUKU_BINDER_READY =
            "com.ritelt.regionoverride.action.SHIZUKU_BINDER_READY"
        const val ACTION_WATCHDOG_CHECK =
            "com.ritelt.regionoverride.action.WATCHDOG_CHECK"
        const val ACTION_WATCHDOG_RESTORE =
            "com.ritelt.regionoverride.action.WATCHDOG_RESTORE"
        private const val REQUEST_CODE_AUTO_RESTART = 7701
        private const val REQUEST_CODE_WATCHDOG_CHECK = 7702

        fun scheduleWatchdogCheck(context: Context, enabled: Boolean) {
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = Intent(context, BootRestoreReceiver::class.java).apply {
                action = ACTION_WATCHDOG_CHECK
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE_WATCHDOG_CHECK,
                intent,
                flags
            )
            if (!enabled) {
                alarmManager.cancel(pendingIntent)
                return
            }
            val triggerAtMillis = SystemClock.elapsedRealtime() + SpoofWatchdog.WATCHDOG_ALARM_INTERVAL_MS
            // Non-wakeup ELAPSED_REALTIME: never wakes the CPU from deep sleep (zero Doze battery drain);
            // fires only when the device is already awake.
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME,
                triggerAtMillis,
                pendingIntent
            )
        }

        fun schedulePeriodicRestart(context: Context, intervalMinutes: Int) {
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = Intent(context, BootRestoreReceiver::class.java).apply {
                action = ACTION_AUTO_RESTART_SPOOF
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                REQUEST_CODE_AUTO_RESTART,
                intent,
                flags
            )
            if (intervalMinutes <= 0) {
                alarmManager.cancel(pendingIntent)
                return
            }
            val triggerAtMillis =
                SystemClock.elapsedRealtime() + intervalMinutes.coerceAtLeast(1) * 60_000L
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                } else {
                    alarmManager.setExact(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                }
            } catch (_: SecurityException) {
                alarmManager.set(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
            }
        }
    }
}
