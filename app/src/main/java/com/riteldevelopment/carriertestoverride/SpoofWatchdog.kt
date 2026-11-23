package com.riteldevelopment.carriertestoverride

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.telephony.CarrierConfigManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.riteldevelopment.carriertestoverride.data.FirmwareProfile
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
 * 1. Periodically checks every 2 minutes (in-process while screen is on) and every 15 minutes
 *    (non-wakeup AlarmManager via [BootRestoreReceiver]) whether the active SIM MCC/MNC,
 *    SIM country ISO, and CarrierConfig tweaks (5 signal bars, LTE+, Honest Network Indicator)
 *    are still live.
 * 2. Listens for telephony state changes (`CARRIER_CONFIG_CHANGED`, `SIM_STATE_CHANGED`,
 *    `SERVICE_STATE`, `AIRPLANE_MODE`, `ACTION_SCREEN_ON`, `OnSubscriptionsChangedListener`).
 * 3. Inspects RAW `TelephonyManager.simOperator`, `gsm.sim.operator.numeric`,
 *    `TelephonyManager.simCountryIso`, `gsm.sim.operator.iso-country`, and
 *    `CarrierConfigManager.getConfigForSubId(subId)` independently so that a partial drop
 *    (e.g. `gsm.sim.operator.numeric` reverting to `25011` while `CarrierConfig` still shows
 *    `AT&T / us`, or `inflate_signal_strength_bool` / honest network keys resetting) is ALWAYS
 *    detected and healed immediately without waiting for a full disguise loss.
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
        AppLogger.init(appContext)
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
        val enabled = store.spoofWatchdogEnabled()
        AppLogger.i(TAG, "Watchdog registered (enabled=$enabled, mode=${store.privilegeMode()})")
        syncSchedule(appContext, enabled)
    }

    fun onToggleChanged(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext ?: context
        AppLogger.i(TAG, "Watchdog toggle changed -> enabled=$enabled")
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
     * Inspects raw `TelephonyManager`, `SystemProperties`, and `CarrierConfigManager` values for
     * every ready SIM slot and returns a descriptive list of dropped layers/tweaks (empty if all OK).
     */
    fun detectDroppedReasons(context: Context, store: OverrideStore): List<String> {
        val hasDisguise = store.isOverrideActive()
        val hasTweaks = store.hasAnyAospCarrierTweakEnabled()
        if (!hasDisguise && !hasTweaks) return emptyList()

        val savedDisguises = if (hasDisguise) store.loadAllActiveDisguises() else emptyList()
        val scan = SimRepository(context, store).scan() as? SimScan.Success ?: return emptyList()
        val readySims = scan.sims.filter { it.isReady }
        if (readySims.isEmpty()) return emptyList()

        val tm = context.getSystemService(TelephonyManager::class.java)
        val ccm = context.getSystemService(CarrierConfigManager::class.java)
        val isOneUi = FirmwareProfile.isSamsungOneUi()
        val expectInflate5Bars = !isOneUi && store.inflateSignalStrength()
        val expectForceLtePlus = !isOneUi && store.forceLtePlusAggregation()
        val expectHonestNet = store.honestNetworkAndSignal()

        val drops = mutableListOf<String>()

        for (saved in savedDisguises) {
            val sim = readySims.firstOrNull { it.slotIndex == saved.slotIndex }
                ?: readySims.firstOrNull { it.subId == saved.subId }
                ?: continue

            val subTm = runCatching { tm?.createForSubscriptionId(sim.subId) }.getOrNull()
            val rawTmNumeric = runCatching { subTm?.simOperator.orEmpty() }.getOrDefault("")
            val rawPropNumeric = readSlotSystemProp("gsm.sim.operator.numeric", sim.slotIndex)
            val rawTmIso = runCatching { subTm?.simCountryIso.orEmpty() }.getOrDefault("")
            val rawPropIso = readSlotSystemProp("gsm.sim.operator.iso-country", sim.slotIndex)

            val skipMccCheckForNonRootNoApn =
                store.preserveApnMode() && store.privilegeMode() == PrivilegeMode.SHIZUKU
            if (saved.simIdentity && saved.mccMnc.isNotBlank() && !skipMccCheckForNonRootNoApn) {
                val tmMismatch = rawTmNumeric.isNotBlank() &&
                    !rawTmNumeric.equals(saved.mccMnc, ignoreCase = true)
                val propMismatch = rawPropNumeric.isNotBlank() &&
                    !rawPropNumeric.equals(saved.mccMnc, ignoreCase = true)
                if (tmMismatch || propMismatch) {
                    drops.add(
                        "SIM_MCC_MNC_DROPPED(slot=${sim.slotIndex},subId=${sim.subId}," +
                            "expected=${saved.mccMnc},tm=$rawTmNumeric,prop=$rawPropNumeric)"
                    )
                }
            }

            if (saved.appCountry && saved.countryIso.isNotBlank()) {
                val tmIsoMismatch = rawTmIso.isNotBlank() &&
                    !rawTmIso.equals(saved.countryIso, ignoreCase = true)
                val propIsoMismatch = rawPropIso.isNotBlank() &&
                    !rawPropIso.equals(saved.countryIso, ignoreCase = true)
                if (tmIsoMismatch || propIsoMismatch) {
                    drops.add(
                        "SIM_ISO_DROPPED(slot=${sim.slotIndex},subId=${sim.subId}," +
                            "expected=${saved.countryIso},tm=$rawTmIso,prop=$rawPropIso)"
                    )
                }
            }
        }

        if (hasTweaks && ccm != null) {
            for (sim in readySims) {
                val cfg = runCatching { ccm.getConfigForSubId(sim.subId) }.getOrNull() ?: continue
                if (expectInflate5Bars) {
                    val actualInflate = cfg.getBoolean(CarrierConfigBridge.KEY_INFLATE_SIGNAL_STRENGTH, false)
                    if (!actualInflate) {
                        drops.add("TWEAK_5BARS_DROPPED(slot=${sim.slotIndex},subId=${sim.subId},inflate_signal_strength_bool=false)")
                    }
                }
                if (expectForceLtePlus) {
                    val hideLtePlus = cfg.getBoolean(CarrierConfigBridge.KEY_HIDE_LTE_PLUS_DATA_ICON, true)
                    if (hideLtePlus) {
                        drops.add("TWEAK_LTE_PLUS_DROPPED(slot=${sim.slotIndex},subId=${sim.subId},hide_lte_plus=true)")
                    }
                }
                if (expectHonestNet) {
                    val show4gFor3g = cfg.getBoolean(CarrierConfigBridge.KEY_SHOW_4G_FOR_3G_DATA_ICON, true)
                    val icon5g = cfg.getString(CarrierConfigBridge.KEY_5G_ICON_CONFIGURATION, "").orEmpty()
                    if (show4gFor3g || icon5g != CarrierConfigBridge.HONEST_5G_ICON_CONFIG) {
                        drops.add(
                            "TWEAK_HONEST_NET_DROPPED(slot=${sim.slotIndex},subId=${sim.subId}," +
                                "show4gFor3g=$show4gFor3g,5gIcon=$icon5g)"
                        )
                    }
                }
            }
        }

        return drops
    }

    fun isDisguiseDropped(context: Context, store: OverrideStore): Boolean =
        detectDroppedReasons(context, store).isNotEmpty()

    fun checkAndHealIfNeeded(context: Context, reason: String) {
        runCatching {
            val appContext = context.applicationContext ?: context
            AppLogger.init(appContext)
            val dpContext = resolveDpContext(appContext)
            val store = OverrideStore(dpContext)
            if (!store.spoofWatchdogEnabled()) return
            if (!store.isOverrideActive() && !store.hasAnyAospCarrierTweakEnabled()) return
            if (BootRestoreService.isRunning()) {
                AppLogger.i(TAG, "Watchdog [$reason]: skipped (BootRestoreService already running)")
                return
            }

            val now = SystemClock.elapsedRealtime()
            val sinceLastHeal = now - lastHealAttemptRealtimeMs.get()
            if (sinceLastHeal < HEAL_COOLDOWN_MS) {
                return
            }

            if (store.privilegeMode() == PrivilegeMode.SHIZUKU && !Shizuku.pingBinder()) {
                runCatching {
                    rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(appContext)
                }
            }

            val drops = detectDroppedReasons(appContext, store)
            if (drops.isNotEmpty()) {
                lastHealAttemptRealtimeMs.set(now)
                AppLogger.w(
                    TAG,
                    "Watchdog [$reason] DETECTED DROP (${drops.joinToString("; ")}) -> launching BootRestoreService(WATCHDOG_RESTORE)"
                )
                BootRestoreService.start(dpContext, BootRestoreReceiver.ACTION_WATCHDOG_RESTORE)
            } else if (reason == "alarm_watchdog_check" || reason == "periodic_2m" || reason == "toggle_enabled") {
                AppLogger.i(TAG, "Watchdog [$reason]: OK (all SIM layers & CarrierConfig tweaks intact)")
            }
        }.onFailure { t ->
            AppLogger.e(TAG, "Watchdog check failed ($reason)", t)
        }
    }

    private fun readSlotSystemProp(key: String, slot: Int): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        val get = sp.getMethod("get", String::class.java, String::class.java)
        val raw = (get.invoke(null, key, "") as? String).orEmpty().trim()
        if (raw.isEmpty()) return@runCatching ""
        val parts = raw.split(",")
        val slotValue = parts.getOrNull(slot)?.trim().orEmpty()
        if (slotValue.isNotEmpty()) slotValue else parts.firstOrNull()?.trim().orEmpty()
    }.getOrDefault("")

    private fun resolveDpContext(context: Context): Context = runCatching {
        if (context.isDeviceProtectedStorage) context
        else context.createDeviceProtectedStorageContext() ?: context
    }.getOrDefault(context)
}

