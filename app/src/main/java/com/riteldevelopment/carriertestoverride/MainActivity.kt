package com.riteldevelopment.carriertestoverride

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riteldevelopment.carriertestoverride.data.RootController
import com.riteldevelopment.carriertestoverride.ui.OverrideActions
import com.riteldevelopment.carriertestoverride.ui.OverrideScreen
import com.riteldevelopment.carriertestoverride.ui.OverrideViewModel
import com.riteldevelopment.carriertestoverride.ui.theme.CarrierOverrideTheme

class MainActivity : ComponentActivity() {

    private val viewModel: OverrideViewModel by viewModels()

    /**
     * Registered as a field because `registerForActivityResult` has to run before the activity is
     * started. The result is not read: the next SIM scan asks the system what it is actually allowed to
     * do, which is the answer that matters, and the app asks only once whichever way this goes.
     */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * Runs `RootController.probeRootShellBlocking()` on `App.executor` once the Activity window
     * is visible, preventing concurrent overlapping `su` spawns via `RootController.checkInFlight`.
     */
    private fun checkRoot() {
        if (RootController.nativeRootGranted) {
            viewModel.onNativeRootAccessResult(true)
            return
        }
        if (!RootController.checkInFlight.compareAndSet(false, true)) return
        App.executor.submit {
            val isRoot = try {
                RootController.probeRootShellBlocking()
            } finally {
                RootController.checkInFlight.set(false)
            }
            App.handler.post {
                viewModel.onNativeRootAccessResult(isRoot)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Called before super.onCreate so the decor is laid out edge to edge from the first frame.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            CarrierOverrideTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                // Driven by state rather than by a lifecycle callback: the first time this matters is
                // usually an apply made with the screen already open, and no resume follows that.
                LaunchedEffect(state.notificationPromptDue) {
                    if (!state.notificationPromptDue) return@LaunchedEffect
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
                    viewModel.markNotificationPromptShown()
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                LaunchedEffect(state.shouldAutoMinimizeToBack) {
                    if (!state.shouldAutoMinimizeToBack) return@LaunchedEffect
                    viewModel.consumeAutoMinimizeToBack()
                    runCatching {
                        moveTaskToBack(true)
                    }
                }
                OverrideScreen(
                    state = state,
                    actions = OverrideActions(
                        onSelectSim = viewModel::selectSim,
                        onSelectPreset = viewModel::selectPreset,
                        onMccMncChange = viewModel::setMccMnc,
                        onCountryIsoChange = viewModel::setCountryIso,
                        onCarrierNameChange = viewModel::setCarrierName,
                        onSimIdentityLayerChange = viewModel::setSimIdentityLayer,
                        onAppCountryLayerChange = viewModel::setAppCountryLayer,
                        onCarrierNameOverrideChange = viewModel::setCarrierNameOverride,
                        onWipeModeChange = viewModel::setWipeMode,
                        onRelaunchChange = viewModel::setRelaunchApps,
                        onApply = viewModel::requestApply,
                        onRestore = viewModel::requestRestore,
                        onClearAll = viewModel::requestClearAll,
                        onRefreshApps = viewModel::requestRefreshApps,
                        onRescan = viewModel::refreshSims,
                        onCancel = viewModel::cancelOperation,
                        onOpenShizuku = viewModel::openShizuku,
                        onOpenGitHub = viewModel::openGitHubProject,
                        onReportIssue = viewModel::openGitHubIssue,
                        onOpenLanguageSettings = viewModel::openLanguageSettings,
                        onChooseTargetApps = viewModel::requestChooseTargetApps,
                        onToggleTargetApp = viewModel::toggleTargetApp,
                        onConfirmTargetApps = viewModel::confirmTargetApps,
                        onResetTargetApps = viewModel::resetTargetApps,
                        onDismissDialog = viewModel::dismissDialog,
                        onConfirmRestoreWithoutMarkers = viewModel::confirmRestoreWithoutMarkers,
                        onConfirmClearAll = viewModel::confirmClearAll,
                        onConfirmWipeData = viewModel::confirmWipeData,
                        onPrivilegeModeChange = viewModel::setPrivilegeMode,
                        onAutoRestoreOnBootChange = viewModel::setAutoRestoreOnBoot,
                        onBootRadioHoldChange = viewModel::setBootRadioHoldEnabled,
                        onSpoofWatchdogChange = viewModel::setSpoofWatchdogEnabled,
                        onSpoofNetworkOperatorRootChange = viewModel::setSpoofNetworkOperatorRoot,
                        onBootRestoreDelayChange = viewModel::setBootRestoreDelaySeconds,
                        onAutoRestartIntervalChange = viewModel::setAutoRestartIntervalMinutes,
                        onInflateSignalStrengthChange = viewModel::setInflateSignalStrength,
                        onForceLtePlusAggregationChange = viewModel::setForceLtePlusAggregation,
                        onHonestNetworkAndSignalChange = viewModel::setHonestNetworkAndSignal,
                        onCustomRatIconsChange = viewModel::setCustomRatIconsEnabled,
                        onOpenRootManager = viewModel::openRootManager,
                        onRequestRootInteractive = viewModel::requestRootPermissionInteractive,
                        onRequestInitialRoot = viewModel::requestInitialRootOnScreenFocus,
                        onEmergencyRepairModem = viewModel::emergencyRepairModemAndSim,
                        onApplyBothSims = viewModel::requestApplyBothSims,
                        onSelectTab = viewModel::setActiveTab,
                        onPixelImsConfigChange = viewModel::setPixelImsConfig,
                        onApplyPixelIms = viewModel::applyPixelIms,
                        onResetPixelIms = viewModel::resetPixelIms,
                        onRestartIms = viewModel::restartImsRegistration,
                        onInjectApn = viewModel::injectDefaultApn,
                        onCaptivePortalFix = viewModel::applyCaptivePortalFix,
                        onOpenOverlayPermission = viewModel::openOverlayPermissionSettings,
                        onOpenLogs = viewModel::openLogsDialog,
                        onRefreshLogs = viewModel::refreshLogsDialog,
                        onCopyLogs = viewModel::copyLogsToClipboard,
                        onShareLogs = viewModel::shareLogs,
                        onClearLogs = viewModel::clearLogs,
                        onCheckUpdates = { viewModel.checkForUpdates(openDialog = true) },
                        onOpenUpdateDialog = viewModel::openUpdateDialog,
                        onSaveUpdateRepo = viewModel::setUpdateGithubRepo,
                        onDownloadUpdate = viewModel::downloadAndInstallUpdate,
                        onInstallDownloadedApk = viewModel::installDownloadedApk,
                        onOpenReleasePage = viewModel::openReleasePage,
                    ),
                )
            }
        }
    }

    /** The activity is `singleTop`, so a second tap on the notification lands here, not in onCreate. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        activityVisible.set(true)
        cancelAutoLaunchNotification(applicationContext)
        // Shizuku may have been started or revoked, a SIM swapped, or a target app installed or removed
        // while this screen was in the background.
        viewModel.refreshOverlayPermission()
        viewModel.refreshShizuku()
        viewModel.refreshRoot()
        viewModel.refreshSims()
        viewModel.refreshTargetApps()
        viewModel.ensureShizukuBootRestoreRunning()
        SpoofWatchdog.onAppResumed(applicationContext)
    }

    override fun onPause() {
        activityVisible.set(false)
        super.onPause()
    }

    override fun onDestroy() {
        activityVisible.set(false)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (
            hasFocus &&
            !RootController.nativeRootGranted &&
            viewModel.state.value.privilegeMode != com.riteldevelopment.carriertestoverride.data.PrivilegeMode.SHIZUKU &&
            initialRootPromptAttempted.compareAndSet(false, true)
        ) {
            App.handler.postDelayed(
                {
                    if (hasWindowFocus() && !isFinishing && !isDestroyed) {
                        checkRoot()
                    } else {
                        initialRootPromptAttempted.set(false)
                    }
                },
                800L,
            )
        }
    }

    /**
     * Handles notification Restore actions and post-boot Shizuku auto-open/auto-minimize triggers.
     */
    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_RESTORE -> {
                val subId = intent.getIntExtra(EXTRA_SUB_ID, -1)
                intent.action = Intent.ACTION_MAIN
                viewModel.restoreFromNotification(subId)
            }
            ACTION_SHIZUKU_BOOT_AUTO_RESTORE -> {
                intent.action = Intent.ACTION_MAIN
                viewModel.onShizukuBootAutoRestoreLaunched()
            }
        }
    }

    companion object {
        private const val TAG = "MainActivity"

        /** Set on the pending intent behind the notification's Restore action. */
        const val ACTION_RESTORE = "com.ritelt.regionoverride.action.RESTORE"

        /** Set when auto-opening MainActivity after reboot in Shizuku mode so it minimizes after restore. */
        const val ACTION_SHIZUKU_BOOT_AUTO_RESTORE =
            "com.ritelt.regionoverride.action.SHIZUKU_BOOT_AUTO_RESTORE"

        const val EXTRA_SUB_ID = "com.ritelt.regionoverride.extra.SUB_ID"

        private const val CHANNEL_ID_SHIZUKU_AUTOLAUNCH = "shizuku_boot_autolaunch"
        private const val NOTIFICATION_ID_SHIZUKU_AUTOLAUNCH = 4202

        private val initialRootPromptAttempted = java.util.concurrent.atomic.AtomicBoolean(false)
        private val activityVisible = java.util.concurrent.atomic.AtomicBoolean(false)

        fun isActivityVisible(): Boolean = activityVisible.get()

        fun createShizukuAutoRestoreIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_SHIZUKU_BOOT_AUTO_RESTORE
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }

        fun cancelAutoLaunchNotification(context: Context) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.cancel(NOTIFICATION_ID_SHIZUKU_AUTOLAUNCH)
            }
        }

        /**
         * Opens [MainActivity] automatically after reboot in Shizuku mode so it receives the Shizuku
         * binder, applies the saved spoof + tweaks, and minimizes itself via `moveTaskToBack(true)`.
         *
         * When `Settings.canDrawOverlays(context)` is granted (either automatically via Shizuku
         * `appops` or by the user), briefly attaches a 1x1 transparent `TYPE_APPLICATION_OVERLAY`
         * view to `WindowManager` right before `startActivity`, which elevates the process to a
         * visible-window state and bypasses Android 12–16 BAL restrictions across all ROMs.
         */
        fun launchForShizukuAutoRestore(context: Context, triggerAction: String) {
            if (activityVisible.get()) return
            val appCtx = context.applicationContext ?: context
            val pm = appCtx.getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isInteractive) {
                return
            }
            val launchIntent = createShizukuAutoRestoreIntent(appCtx)
            App.handler.post {
                if (activityVisible.get()) return@post
                var overlayView: View? = null
                val wm = appCtx.getSystemService(WindowManager::class.java)
                val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                    Settings.canDrawOverlays(appCtx)
                if (canOverlay && wm != null) {
                    runCatching {
                        val view = View(appCtx)
                        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        } else {
                            @Suppress("DEPRECATION")
                            WindowManager.LayoutParams.TYPE_PHONE
                        }
                        val params = WindowManager.LayoutParams(
                            1,
                            1,
                            type,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                            PixelFormat.TRANSLUCENT,
                        ).apply {
                            gravity = Gravity.TOP or Gravity.START
                        }
                        wm.addView(view, params)
                        overlayView = view
                    }
                }

                runCatching {
                    appCtx.startActivity(launchIntent)
                    Log.i(TAG, "Auto-opened MainActivity for Shizuku boot restore ($triggerAction)")
                }.onFailure { t ->
                    Log.w(TAG, "Direct MainActivity startActivity blocked ($triggerAction): ${t.message}")
                }

                if (overlayView != null && wm != null) {
                    val viewToRemove = overlayView
                    App.handler.postDelayed({
                        runCatching { wm.removeViewImmediate(viewToRemove) }
                    }, 450L)
                }

                App.handler.postDelayed({
                    if (!activityVisible.get() && !BootRestoreService.isBootCompletedInSession()) {
                        postFullScreenAutoRestoreNotification(appCtx)
                    }
                }, 550L)
            }
        }

        private fun postFullScreenAutoRestoreNotification(context: Context) {
            runCatching {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        CHANNEL_ID_SHIZUKU_AUTOLAUNCH,
                        "Автостарт Shizuku после перезагрузки",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Автоматическое открытие и сворачивание для подхвата Shizuku после ребута"
                        setSound(null, null)
                        enableVibration(false)
                    }
                    nm.createNotificationChannel(channel)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    4202,
                    createShizukuAutoRestoreIntent(context),
                    flags,
                )
                val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Notification.Builder(context, CHANNEL_ID_SHIZUKU_AUTOLAUNCH)
                } else {
                    @Suppress("DEPRECATION")
                    Notification.Builder(context)
                }
                val notification = builder
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentTitle("Восстановление подмены через Shizuku")
                    .setContentText("Нажмите, если приложение не открылось автоматически после перезагрузки")
                    .setContentIntent(pendingIntent)
                    .setFullScreenIntent(pendingIntent, true)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_CALL)
                    .build()
                nm.notify(NOTIFICATION_ID_SHIZUKU_AUTOLAUNCH, notification)
            }
        }
    }
}
