package com.riteldevelopment.carriertestoverride

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.PrivilegeMode
import com.riteldevelopment.carriertestoverride.data.SimRepository
import com.riteldevelopment.carriertestoverride.data.SimScan
import com.topjohnwu.superuser.Shell
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class App : Application() {
    companion object {
        private const val TAG = "CountryImsApp"
        lateinit var instance: App
            private set
        val executor by lazy { Executors.newCachedThreadPool() }
        val handler = Handler(Looper.getMainLooper())
    }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        executor.execute {
            runCatching {
                val dpContext = if (isDeviceProtectedStorage) {
                    this
                } else {
                    createDeviceProtectedStorageContext() ?: this
                }
                val store = OverrideStore(dpContext)
                if (store.privilegeMode() != PrivilegeMode.SHIZUKU) return@execute
                if (!store.autoRestoreOnBoot()) return@execute
                val hasWork = store.loadAllActiveDisguises().isNotEmpty() ||
                    store.isOverrideActive() ||
                    store.hasSavedEditorState() ||
                    store.loadPixelImsConfig() != null ||
                    store.hasAnyAospCarrierTweakEnabled()
                if (!hasWork) return@execute

                val sims = (SimRepository(this, store).scan() as? SimScan.Success)?.sims.orEmpty()
                val allDisguised = sims.isNotEmpty() && sims.all { it.disguised }
                if (!allDisguised) {
                    AppLogger.i(TAG, "Shizuku binder received in background -> starting BootRestoreService")
                    BootRestoreService.start(dpContext, BootRestoreReceiver.ACTION_SHIZUKU_BINDER_READY)
                }
            }.onFailure { t ->
                AppLogger.w(TAG, "Failed to auto-trigger Shizuku restore on binder received", t)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        AppLogger.init(this)
        runCatching {
            val dpCtx = if (isDeviceProtectedStorage) this else (createDeviceProtectedStorageContext() ?: this)
            val store = OverrideStore(dpCtx)
            AppLogger.i(
                TAG,
                "App.onCreate v${BuildConfig.VERSION_NAME} mode=${store.privilegeMode()} bootRestore=${store.autoRestoreOnBoot()} watchdog=${store.spoofWatchdogEnabled()} inflate5Bars=${store.inflateSignalStrength()} ltePlus=${store.forceLtePlusAggregation()} honestNet=${store.honestNetworkAndSignal()}"
            )
        }
        Shell.enableVerboseLogging = BuildConfig.DEBUG
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setTimeout(30)
        )
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        }
        runCatching {
            SpoofWatchdog.register(this)
        }
    }
}
