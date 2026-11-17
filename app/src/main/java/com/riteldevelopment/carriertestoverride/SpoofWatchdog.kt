package com.riteldevelopment.carriertestoverride

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.telephony.CarrierConfigManager
import android.telephony.SubscriptionManager
import android.util.Log
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.SimRepository
import com.riteldevelopment.carriertestoverride.data.SimScan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Background Watchdog for both **Root** and **Shizuku** modes:
 * 1. Periodically checks every 60s (in-process) and every 2 minutes (via [BootRestoreReceiver] AlarmManager)
 *    whether the active SIM country/operator disguise is still live.
 * 2. Listens for telephony state changes (`CARRIER_CONFIG_CHANGED`, `SIM_STATE_CHANGED`, `SERVICE_STATE`,
 *    `AIRPLANE_MODE`, and `OnSubscriptionsChangedListener`) that happen after signal loss, cell tower
 *    handover, airplane mode exit, or modem/SIM reload.
 * 3. If it detects that the disguise has dropped on any active SIM (`!sim.disguised` while `sim.isReady`),
 *    automatically launches [BootRestoreService] with [BootRestoreReceiver.ACTION_WATCHDOG_RESTORE] to
 *    restore the spoof in the background without opening the app.
 */
object SpoofWatchdog {
    private const val TAG = "SpoofWatchdog"
    const val WATCHDOG_ALARM_INTERVAL_MS = 15 * 60_000L
    private const val IN_PROCESS_CHECK_INTERVAL_MS = 120_000L
    private const val EVENT_DEBOUNCE_MS = 2_200L
    private const val HEAL_COOLDOWN_MS = 12_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registered = AtomicBoolean(false)
    private val lastHealAttemptRealtimeMs = AtomicLong(0L)
    @Volatile
    private var debounceJob: Job? = null
    @Volatile
    private var periodicJob: Job? = null

    fun register(context: Context) {
        val appContext = context.applicationContext ?: context
        if (!registered.compareAndSet(false, true)) return

        val filter = IntentFilter().apply {
            addAction(CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED)
            addAction("android.intent.action.SIM_STATE_CHANGED")
            addAction("android.intent.action.SERVICE_STATE")
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(telephonyEventReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(telephonyEventReceiver, filter)
            }
        }

        runCatching {
            val sm = appContext.getSystemService(SubscriptionManager::class.java)
            @Suppress("DEPRECATION")
            sm?.addOnSubscriptionsChangedListener(object : SubscriptionManager.OnSubscriptionsChangedListener() {
                override fun onSubscriptionsChanged() {
                    scheduleDebouncedCheck(appContext, "subscriptions_changed")
                }
            })
        }

        val dpContext = resolveDpContext(appContext)
        val store = OverrideStore(dpContext)
        syncSchedule(appContext, store.spoofWatchdogEnabled())
    }

    fun onToggleChanged(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext ?: context
        syncSchedule(appContext, enabled)
        if (enabled) {
            scheduleDebouncedCheck(appContext, "toggle_enabled")
        }
    }

    fun onDisguiseApplied(context: Context) {
        val appContext = context.applicationContext ?: context
        lastHealAttemptRealtimeMs.set(SystemClock.elapsedRealtime())
        val store = OverrideStore(resolveDpContext(appContext))
        syncSchedule(appContext, store.spoofWatchdogEnabled())
    }

    private fun syncSchedule(appContext: Context, enabled: Boolean) {
        BootRestoreReceiver.scheduleWatchdogCheck(appContext, enabled)
        periodicJob?.cancel()
        if (enabled) {
            periodicJob = scope.launch {
                val powerManager = appContext.getSystemService(android.os.PowerManager::class.java)
                while (isActive) {
                    delay(IN_PROCESS_CHECK_INTERVAL_MS)
                    // Do not run periodic polling while screen is off; telephony broadcasts and
                    // ACTION_SCREEN_ON handle any state change without keeping the CPU busy.
                    if (powerManager?.isInteractive != false) {
                        checkAndHealIfNeeded(appContext, "periodic_2m")
                    }
                }
            }
        }
    }

    private val telephonyEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val action = intent?.action ?: return
            scheduleDebouncedCheck(context.applicationContext ?: context, "broadcast:$action")
        }
    }

    fun scheduleDebouncedCheck(context: Context, reason: String) {
        val appContext = context.applicationContext ?: context
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(EVENT_DEBOUNCE_MS)
            checkAndHealIfNeeded(appContext, reason)
        }
    }

    /**
     * Returns true if at least one saved SIM disguise is expected to be active on a READY SIM card,
     * but the SIM currently reports its real unspoofed identity instead.
     */
    fun isDisguiseDropped(context: Context, store: OverrideStore): Boolean {
        if (!store.spoofWatchdogEnabled()) return false
        if (!store.isOverrideActive()) return false
        val savedDisguises = store.loadAllActiveDisguises()
        if (savedDisguises.isEmpty()) return false

        val scan = SimRepository(context, store).scan() as? SimScan.Success ?: return false
        val readySims = scan.sims.filter { it.isReady && it.operatorNumeric.isNotBlank() }
        if (readySims.isEmpty()) return false

        return savedDisguises.any { saved ->
            val sim = readySims.firstOrNull { it.slotIndex == saved.slotIndex }
                ?: readySims.firstOrNull { it.subId == saved.subId }
                ?: return@any false

            val simDropped = saved.simIdentity &&
                saved.mccMnc.isNotBlank() &&
                !sim.operatorNumeric.equals(saved.mccMnc, ignoreCase = true) &&
                !sim.disguised

            val countryDropped = !saved.simIdentity &&
                saved.appCountry &&
                saved.countryIso.isNotBlank() &&
                !sim.countryIso.equals(saved.countryIso, ignoreCase = true) &&
                !sim.disguised

            simDropped || countryDropped
        }
    }

    fun checkAndHealIfNeeded(context: Context, reason: String) {
        runCatching {
            val appContext = context.applicationContext ?: context
            val dpContext = resolveDpContext(appContext)
            val store = OverrideStore(dpContext)
            if (!store.spoofWatchdogEnabled()) return
            if (!store.isOverrideActive()) return
            if (BootRestoreService.isRunning()) return

            val now = SystemClock.elapsedRealtime()
            if (now - lastHealAttemptRealtimeMs.get() < HEAL_COOLDOWN_MS) return

            if (store.privilegeMode() == PrivilegeMode.SHIZUKU && !Shizuku.pingBinder()) {
                runCatching {
                    rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(appContext)
                }
            }

            if (isDisguiseDropped(appContext, store)) {
                lastHealAttemptRealtimeMs.set(now)
                Log.i(TAG, "Watchdog [$reason]: detected SIM disguise drop -> starting BootRestoreService")
                BootRestoreService.start(dpContext, BootRestoreReceiver.ACTION_WATCHDOG_RESTORE)
            }
        }.onFailure { t ->
            Log.w(TAG, "Watchdog check failed ($reason)", t)
        }
    }

    private fun resolveDpContext(context: Context): Context = runCatching {
        if (context.isDeviceProtectedStorage) context
        else context.createDeviceProtectedStorageContext() ?: context
    }.getOrDefault(context)
}
