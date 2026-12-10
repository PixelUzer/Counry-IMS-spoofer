package com.riteldevelopment.carriertestoverride

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telephony.CarrierConfigManager
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.riteldevelopment.carriertestoverride.data.FirmwareProfile
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.RootController
import com.riteldevelopment.carriertestoverride.data.RootSuCommandExecutor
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
    const val WATCHDOG_ALARM_INTERVAL_MS = 30 * 60_000L
    private const val IN_PROCESS_CHECK_INTERVAL_MS = 10 * 60_000L
    private const val EVENT_DEBOUNCE_MS = 3_000L
    private const val BASE_HEAL_COOLDOWN_MS = 60_000L
    private const val BACKOFF_LEVEL_2_MS = 15 * 60_000L
    private const val BACKOFF_LEVEL_3_MS = 60 * 60_000L
    private const val MAX_CONSECUTIVE_SAME_DRIFT_HEALS = 3
    private const val SILENT_NET_PROP_COOLDOWN_MS = 2_000L
    private const val SILENT_NET_PROP_DEBOUNCE_MS = 450L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registered = AtomicBoolean(false)
    private val healLock = Any()
    private val callbackLock = Any()
    private val serviceStateCallbacks = mutableMapOf<Int, Pair<TelephonyManager, Any>>()
    private val lastHealAttemptRealtimeMs = AtomicLong(0L)
    private val lastSilentNetPropHealRealtimeMs = AtomicLong(0L)
    @Volatile
    private var lastDriftSignature: String = ""
    @Volatile
    private var consecutiveSameDriftCount: Int = 0
    @Volatile
    private var lastLoggedExternalIsoSignature: String = ""
    @Volatile
    private var debounceJob: Job? = null
    @Volatile
    private var silentNetDebounceJob: Job? = null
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
                    syncServiceStateListeners(appContext)
                    scheduleDebouncedCheck(appContext, "subscriptions_changed")
                }
            })
        }

        val dpContext = resolveDpContext(appContext)
        val store = OverrideStore(dpContext)
        val enabled = store.spoofWatchdogEnabled()
        AppLogger.i(TAG, "Watchdog registered (enabled=$enabled, mode=${store.privilegeMode()})")
        syncSchedule(appContext, enabled)
        syncServiceStateListeners(appContext)
    }

    fun onToggleChanged(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext ?: context
        AppLogger.i(TAG, "Watchdog toggle changed -> enabled=$enabled")
        resetBackoffState()
        syncSchedule(appContext, enabled)
        syncServiceStateListeners(appContext)
        if (enabled) {
            scheduleDebouncedCheck(appContext, "toggle_enabled")
        }
    }

    fun onNetworkOperatorSpoofChanged(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext ?: context
        syncServiceStateListeners(appContext)
        if (enabled) {
            scheduleSilentNetMirror(appContext, "net_spoof_enabled")
        }
    }

    fun onDisguiseApplied(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(healLock) {
            lastHealAttemptRealtimeMs.set(SystemClock.elapsedRealtime())
            lastDriftSignature = ""
            consecutiveSameDriftCount = 0
            lastLoggedExternalIsoSignature = ""
        }
        val store = OverrideStore(resolveDpContext(appContext))
        syncSchedule(appContext, store.spoofWatchdogEnabled())
        syncServiceStateListeners(appContext)
    }

    fun onAppResumed(context: Context) {
        val appContext = context.applicationContext ?: context
        syncServiceStateListeners(appContext)
        val store = OverrideStore(resolveDpContext(appContext))
        if (store.spoofNetworkOperatorRoot() && store.isOverrideActive()) {
            scheduleSilentNetMirror(appContext, "app_resumed")
        }
    }

    fun resetBackoffState() {
        synchronized(healLock) {
            lastDriftSignature = ""
            consecutiveSameDriftCount = 0
            lastLoggedExternalIsoSignature = ""
        }
    }

    /**
     * Registers a lightweight per-SIM [TelephonyCallback.ServiceStateListener] (or legacy
     * [PhoneStateListener] on API 29-30) whenever the experimental Root network-operator spoof is
     * active. Android 12+ no longer delivers `android.intent.action.SERVICE_STATE` broadcasts to
     * normal apps, so without this callback a cell-tower handover or 4G<->5G transition could reset
     * `gsm.operator.numeric` back to the real tower MCC/MNC until the next periodic watchdog check.
     *
     * Battery & Root discipline: on every `onServiceStateChanged` callback we ONLY read
     * `SystemProperties` in-process (0 Root calls, ~0.01ms). A silent `resetprop -n` is launched
     * ONLY when `gsm.operator.numeric`, `gsm.operator.iso-country`, or `gsm.operator.alpha`
     * actually drifted away from the saved disguise.
     */
    fun syncServiceStateListeners(context: Context) {
        val appContext = context.applicationContext ?: context
        val store = OverrideStore(resolveDpContext(appContext))
        val shouldListen = store.spoofNetworkOperatorRoot() &&
            store.isOverrideActive() &&
            store.privilegeMode() != PrivilegeMode.SHIZUKU

        if (!shouldListen) {
            unregisterAllServiceStateListeners()
            return
        }

        val tm = appContext.getSystemService(TelephonyManager::class.java) ?: return
        val sm = appContext.getSystemService(SubscriptionManager::class.java)
        val activeSubIds = linkedSetOf<Int>()
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE)
            == PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                @Suppress("MissingPermission")
                sm?.activeSubscriptionInfoList?.forEach { info ->
                    if (info.subscriptionId > 0) activeSubIds.add(info.subscriptionId)
                }
            }
        }
        store.loadAllActiveDisguises().forEach { saved ->
            if (saved.subId > 0) activeSubIds.add(saved.subId)
        }
        if (activeSubIds.isEmpty()) return

        synchronized(callbackLock) {
            val staleSubIds = serviceStateCallbacks.keys.filter { it !in activeSubIds }
            for (staleId in staleSubIds) {
                serviceStateCallbacks.remove(staleId)?.let { (subTm, cb) ->
                    unregisterSingleCallback(subTm, cb)
                }
            }

            for (subId in activeSubIds) {
                if (serviceStateCallbacks.containsKey(subId)) continue
                val subTm = runCatching { tm.createForSubscriptionId(subId) }.getOrNull() ?: continue
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val cb = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                        override fun onServiceStateChanged(serviceState: ServiceState) {
                            onLiveServiceStateEvent(appContext, subId)
                        }
                    }
                    runCatching {
                        subTm.registerTelephonyCallback(appContext.mainExecutor, cb)
                        serviceStateCallbacks[subId] = subTm to cb
                        AppLogger.i(TAG, "Registered ServiceStateListener for subId=$subId")
                    }.onFailure { t ->
                        AppLogger.w(TAG, "Failed to register ServiceStateListener for subId=$subId", t)
                    }
                } else {
                    Handler(Looper.getMainLooper()).post {
                        synchronized(callbackLock) {
                            if (serviceStateCallbacks.containsKey(subId)) return@post
                            @Suppress("DEPRECATION")
                            val listener = object : PhoneStateListener() {
                                @Deprecated("Deprecated in Java")
                                override fun onServiceStateChanged(serviceState: ServiceState?) {
                                    onLiveServiceStateEvent(appContext, subId)
                                }
                            }
                            runCatching {
                                @Suppress("DEPRECATION")
                                subTm.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE)
                                serviceStateCallbacks[subId] = subTm to listener
                            }.onFailure { t ->
                                AppLogger.w(TAG, "Failed to register PhoneStateListener for subId=$subId", t)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun unregisterAllServiceStateListeners() {
        synchronized(callbackLock) {
            val entries = serviceStateCallbacks.values.toList()
            serviceStateCallbacks.clear()
            for ((subTm, cb) in entries) {
                unregisterSingleCallback(subTm, cb)
            }
        }
    }

    private fun unregisterSingleCallback(subTm: TelephonyManager, cb: Any) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && cb is TelephonyCallback) {
                subTm.unregisterTelephonyCallback(cb)
            } else if (cb is PhoneStateListener) {
                @Suppress("DEPRECATION")
                subTm.listen(cb, PhoneStateListener.LISTEN_NONE)
            }
        }
    }

    private fun onLiveServiceStateEvent(appContext: Context, subId: Int) {
        if (BootRestoreService.isRunning()) return
        val store = OverrideStore(resolveDpContext(appContext))
        if (!store.spoofNetworkOperatorRoot() || !store.isOverrideActive()) return
        if (store.privilegeMode() == PrivilegeMode.SHIZUKU) return
        val savedDisguises = store.loadAllActiveDisguises()
        if (!needsSilentNetOperatorRefresh(savedDisguises)) return
        scheduleSilentNetMirror(appContext, "service_state_sub$subId")
    }

    private fun scheduleSilentNetMirror(appContext: Context, reason: String) {
        silentNetDebounceJob?.cancel()
        silentNetDebounceJob = scope.launch {
            delay(SILENT_NET_PROP_DEBOUNCE_MS)
            val store = OverrideStore(resolveDpContext(appContext))
            maybeSilentlyMirrorNetworkOperatorProps(appContext, store, reason)
        }
    }

    private fun syncSchedule(appContext: Context, enabled: Boolean) {
        BootRestoreReceiver.scheduleWatchdogCheck(appContext, enabled)
        periodicJob?.cancel()
        if (enabled) {
            periodicJob = scope.launch {
                val powerManager = appContext.getSystemService(android.os.PowerManager::class.java)
                val fastTickMs = 10_000L
                val fullCheckEveryTicks = (IN_PROCESS_CHECK_INTERVAL_MS / fastTickMs).toInt().coerceAtLeast(1)
                var ticks = 0
                while (isActive) {
                    delay(fastTickMs)
                    ticks += 1
                    // Do not run periodic polling while screen is off; telephony broadcasts and
                    // ACTION_SCREEN_ON handle any state change without keeping the CPU busy.
                    if (powerManager?.isInteractive != false) {
                        if (ticks >= fullCheckEveryTicks) {
                            ticks = 0
                            checkAndHealIfNeeded(appContext, "periodic_10m")
                        } else if (!BootRestoreService.isRunning()) {
                            // Fast 10-second in-memory SystemProperties check (0 Root calls unless
                            // gsm.operator.* actually drifted on a cell tower handover).
                            val store = OverrideStore(resolveDpContext(appContext))
                            maybeSilentlyMirrorNetworkOperatorProps(appContext, store, "fast_screen_poll")
                        }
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
     *
     * Important guard against infinite Root loops:
     * If `saved.simIdentity` is active and BOTH `tm.simOperator` and `gsm.sim.operator.numeric`
     * still equal the spoofed `saved.mccMnc` (SIM identity is 100% masked), while ONLY
     * `simCountryIso` differs to a DIFFERENT foreign country (NOT the real SIM country from snapshot,
     * e.g. `us` forced by another module/ROM hook while real SIM is `ru` and target is `au`),
     * we do NOT flag a fatal drop — otherwise Watchdog would hammer Root forever every few minutes
     * fighting an external hook that immediately writes `us` back 1 second later.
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
        val externalIsoNotes = mutableListOf<String>()

        for (saved in savedDisguises) {
            val sim = readySims.firstOrNull { it.slotIndex == saved.slotIndex }
                ?: readySims.firstOrNull { it.subId == saved.subId }
                ?: continue

            val subTm = runCatching { tm?.createForSubscriptionId(sim.subId) }.getOrNull()
            val rawTmNumeric = runCatching { subTm?.simOperator.orEmpty() }.getOrDefault("")
            val rawPropNumeric = readSlotSystemProp("gsm.sim.operator.numeric", sim.slotIndex)
            val rawTmIso = runCatching { subTm?.simCountryIso.orEmpty() }.getOrDefault("")
            val rawPropIso = readSlotSystemProp("gsm.sim.operator.iso-country", sim.slotIndex)

            var simMccMncIntact = false
            if (saved.simIdentity && saved.mccMnc.isNotBlank()) {
                val tmMismatch = rawTmNumeric.isNotBlank() &&
                    !rawTmNumeric.equals(saved.mccMnc, ignoreCase = true)
                val propMismatch = rawPropNumeric.isNotBlank() &&
                    !rawPropNumeric.equals(saved.mccMnc, ignoreCase = true)
                if (tmMismatch || propMismatch) {
                    drops.add(
                        "SIM_MCC_MNC_DROPPED(slot=${sim.slotIndex},subId=${sim.subId}," +
                            "expected=${saved.mccMnc},tm=$rawTmNumeric,prop=$rawPropNumeric)"
                    )
                } else if (rawTmNumeric.equals(saved.mccMnc, ignoreCase = true) ||
                    rawPropNumeric.equals(saved.mccMnc, ignoreCase = true)
                ) {
                    simMccMncIntact = true
                }
            }

            if (saved.appCountry && saved.countryIso.isNotBlank()) {
                val tmIsoMismatch = rawTmIso.isNotBlank() &&
                    !rawTmIso.equals(saved.countryIso, ignoreCase = true)
                val propIsoMismatch = rawPropIso.isNotBlank() &&
                    !rawPropIso.equals(saved.countryIso, ignoreCase = true)
                if (tmIsoMismatch || propIsoMismatch) {
                    val snapshot = store.snapshot(sim.subId)
                    val realIso = snapshot.countryIso?.trim()?.lowercase()
                        ?.takeIf { it.length == 2 }
                        ?: snapshot.mccMnc?.let {
                            com.riteldevelopment.carriertestoverride.data.countryIsoForMccMnc(it).lowercase()
                        }?.takeIf { it.length == 2 }
                        ?: sim.realCountryIso.trim().lowercase().takeIf { it.length == 2 }
                        ?: ""
                    val revertedToRealCountry = realIso.isNotEmpty() &&
                        (rawTmIso.equals(realIso, ignoreCase = true) ||
                            rawPropIso.equals(realIso, ignoreCase = true))

                    if (simMccMncIntact && realIso.isNotEmpty() && !revertedToRealCountry) {
                        // SIM MCC/MNC is still spoofed and ISO is a different foreign country (not the real SIM
                        // country) — almost certainly written by an external module/system hook. Ignore to avoid
                        // looping Root every few minutes.
                        externalIsoNotes.add(
                            "slot=${sim.slotIndex},subId=${sim.subId},expected=${saved.countryIso},tm=$rawTmIso,prop=$rawPropIso,real=$realIso"
                        )
                    } else {
                        drops.add(
                            "SIM_ISO_DROPPED(slot=${sim.slotIndex},subId=${sim.subId}," +
                                "expected=${saved.countryIso},tm=$rawTmIso,prop=$rawPropIso)"
                        )
                    }
                }
            }
        }

        if (externalIsoNotes.isNotEmpty()) {
            val sig = externalIsoNotes.joinToString(";")
            if (sig != lastLoggedExternalIsoSignature) {
                lastLoggedExternalIsoSignature = sig
                AppLogger.i(
                    TAG,
                    "Watchdog: SIM MCC/MNC intact; ignoring external foreign ISO override ($sig) to prevent Root heal loop"
                )
            }
        } else {
            lastLoggedExternalIsoSignature = ""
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
            if (BootRestoreService.isRunning()) {
                return
            }
            if (!store.spoofWatchdogEnabled()) {
                maybeSilentlyMirrorNetworkOperatorProps(appContext, store, reason)
                return
            }
            if (!store.isOverrideActive() && !store.hasAnyAospCarrierTweakEnabled()) return

            if (store.privilegeMode() == PrivilegeMode.SHIZUKU && !Shizuku.pingBinder()) {
                runCatching {
                    rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(appContext)
                }
            }

            val drops = detectDroppedReasons(appContext, store)
            if (drops.isEmpty()) {
                synchronized(healLock) {
                    if (consecutiveSameDriftCount > 0) {
                        lastDriftSignature = ""
                        consecutiveSameDriftCount = 0
                    }
                }
                maybeSilentlyMirrorNetworkOperatorProps(appContext, store, reason)
                if (reason == "alarm_watchdog_check" || reason == "periodic_10m" || reason == "toggle_enabled") {
                    AppLogger.i(TAG, "Watchdog [$reason]: OK (all SIM layers & CarrierConfig tweaks intact)")
                }
                return
            }

            val signature = drops.joinToString("; ")
            val now = SystemClock.elapsedRealtime()
            val shouldStartHeal: Boolean
            var backoffLogMessage: String? = null

            synchronized(healLock) {
                if (BootRestoreService.isRunning()) {
                    shouldStartHeal = false
                } else {
                    val isSameDrift = signature == lastDriftSignature
                    val attemptCount = if (isSameDrift) consecutiveSameDriftCount else 0
                    val requiredCooldownMs = when (attemptCount) {
                        0 -> BASE_HEAL_COOLDOWN_MS
                        1 -> BACKOFF_LEVEL_2_MS
                        2 -> BACKOFF_LEVEL_3_MS
                        else -> Long.MAX_VALUE
                    }
                    val sinceLastHeal = now - lastHealAttemptRealtimeMs.get()
                    if (attemptCount >= MAX_CONSECUTIVE_SAME_DRIFT_HEALS) {
                        shouldStartHeal = false
                        if (reason == "alarm_watchdog_check" || reason == "periodic_10m") {
                            backoffLogMessage =
                                "Watchdog [$reason]: paused repeated heal for unchanged drift ($signature) after $attemptCount attempts to prevent Root spam"
                        }
                    } else if (sinceLastHeal < requiredCooldownMs) {
                        shouldStartHeal = false
                    } else {
                        lastHealAttemptRealtimeMs.set(now)
                        if (isSameDrift) {
                            consecutiveSameDriftCount += 1
                        } else {
                            lastDriftSignature = signature
                            consecutiveSameDriftCount = 1
                        }
                        shouldStartHeal = true
                    }
                }
            }

            if (backoffLogMessage != null) {
                AppLogger.i(TAG, backoffLogMessage!!)
            }

            if (shouldStartHeal) {
                AppLogger.w(
                    TAG,
                    "Watchdog [$reason] DETECTED DROP ($signature) [attempt=$consecutiveSameDriftCount/$MAX_CONSECUTIVE_SAME_DRIFT_HEALS] -> launching BootRestoreService(WATCHDOG_RESTORE)"
                )
                BootRestoreService.start(dpContext, BootRestoreReceiver.ACTION_WATCHDOG_RESTORE)
            }
        }.onFailure { t ->
            AppLogger.e(TAG, "Watchdog check failed ($reason)", t)
        }
    }

    /**
     * When the experimental Root network-operator mirror toggle is enabled, `ServiceStateTracker`
     * may rewrite `gsm.operator.numeric` / `gsm.operator.iso-country` back to real tower values
     * during cell handovers or 4G<->5G transitions. Re-applies only `resetprop -n` directly on the
     * persistent Root shell without launching [BootRestoreService] or reloading CarrierConfig/IMS,
     * keeping LTE, 5G, VoLTE, and VoWiFi completely uninterrupted.
     */
    private fun maybeSilentlyMirrorNetworkOperatorProps(
        appContext: Context,
        store: OverrideStore,
        reason: String,
    ) {
        if (!store.spoofNetworkOperatorRoot()) return
        if (store.privilegeMode() == PrivilegeMode.SHIZUKU) return
        if (!store.isOverrideActive()) return
        val airplaneOn = runCatching {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        }.getOrDefault(false)
        if (airplaneOn) return

        val savedDisguises = store.loadAllActiveDisguises()
        if (savedDisguises.isEmpty()) return

        if (!needsSilentNetOperatorRefresh(savedDisguises, appContext)) return

        val now = SystemClock.elapsedRealtime()
        val prev = lastSilentNetPropHealRealtimeMs.get()
        if (now - prev < SILENT_NET_PROP_COOLDOWN_MS) return
        if (!lastSilentNetPropHealRealtimeMs.compareAndSet(prev, now)) return

        scope.launch {
            runCatching {
                val ok = RootSuCommandExecutor(appContext, RootController(appContext))
                    .applySilentNetworkOperatorProps(savedDisguises, store)
                AppLogger.i(TAG, "Watchdog [$reason]: silent net-operator mirror (resetprop -n) ok=$ok")
                if (ok) {
                    syncServiceStateListeners(appContext)
                }
            }.onFailure { t ->
                AppLogger.w(TAG, "Watchdog [$reason]: silent net-operator mirror failed", t)
            }
        }
    }

    private fun needsSilentNetOperatorRefresh(
        savedDisguises: List<OverrideStore.SavedDisguiseConfig>,
        context: Context? = null,
    ): Boolean {
        if (savedDisguises.isEmpty()) return false
        if (context != null) {
            val globalFlagSet = runCatching {
                Settings.Global.getInt(context.contentResolver, "cims_spoof_net_op_root", 0) == 1
            }.getOrDefault(true)
            if (!globalFlagSet) return true
        }
        return savedDisguises.any { saved ->
            val currentNetNum = readSlotSystemProp("gsm.operator.numeric", saved.slotIndex)
            val currentNetIso = readSlotSystemProp("gsm.operator.iso-country", saved.slotIndex)
            val currentNetAlpha = readSlotSystemProp("gsm.operator.alpha", saved.slotIndex)
            if (currentNetNum.isEmpty() && currentNetIso.isEmpty() && currentNetAlpha.isEmpty()) {
                return@any false
            }
            val expectedNum = saved.mccMnc.trim()
            val expectedIso = saved.countryIso.trim().lowercase()
            val expectedAlpha = if (saved.carrierNameOverride) saved.carrierName.trim() else ""
            (expectedNum.isNotEmpty() && !currentNetNum.equals(expectedNum, ignoreCase = true)) ||
                (expectedIso.isNotEmpty() && !currentNetIso.equals(expectedIso, ignoreCase = true)) ||
                (expectedAlpha.isNotEmpty() && !currentNetAlpha.equals(expectedAlpha, ignoreCase = true))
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

