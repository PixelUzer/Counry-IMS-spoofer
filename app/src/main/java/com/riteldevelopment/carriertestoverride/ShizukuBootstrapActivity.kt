package com.riteldevelopment.carriertestoverride

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider

/**
 * Ultra-lightweight 1x1 transparent, zero-animation Activity used ONLY in Shizuku mode
 * when `Shizuku.pingBinder()` is `false` in the background.
 *
 * Why this exists:
 * `RikkaApps/Shizuku`'s `shizuku_server` (`BinderSender.java`) registers `IProcessObserver`
 * (which ONLY implements `onForegroundActivitiesChanged(pid, uid, true)` and ignores foreground
 * services) and `IUidObserver` (which only fires on UID state transitions).
 * Briefly bringing a 1x1 transparent Activity to the foreground for ~80ms causes
 * `ActivityManagerService` to fire `onForegroundActivitiesChanged(pid, uid, true)` in
 * `shizuku_server`, which immediately dispatches `sendBinder(uid, pid)` to our `ShizukuProvider`
 * without requiring the user to manually open `MainActivity`.
 */
class ShizukuBootstrapActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var finishedOnce = false

    private val binderListener = Shizuku.OnBinderReceivedListener {
        Log.i(TAG, "Shizuku binder received via ShizukuBootstrapActivity!")
        val trigger = intent?.getStringExtra(EXTRA_TRIGGER_ACTION)
            ?: BootRestoreReceiver.ACTION_SHIZUKU_BINDER_READY
        runCatching {
            BootRestoreService.start(applicationContext, trigger)
        }
        finishSilently()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        overridePendingTransition(0, 0)
        super.onCreate(savedInstanceState)

        runCatching {
            window?.let { win ->
                win.setBackgroundDrawableResource(android.R.color.transparent)
                val params = win.attributes
                params.width = 1
                params.height = 1
                params.gravity = Gravity.TOP or Gravity.START
                params.alpha = 0f
                params.dimAmount = 0f
                win.attributes = params
                win.addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                )
            }
        }

        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderListener)
        }
        runCatching {
            ShizukuProvider.requestBinderForNonProviderProcess(applicationContext)
        }

        if (Shizuku.pingBinder()) {
            val trigger = intent?.getStringExtra(EXTRA_TRIGGER_ACTION)
                ?: BootRestoreReceiver.ACTION_SHIZUKU_BINDER_READY
            runCatching {
                BootRestoreService.start(applicationContext, trigger)
            }
            finishSilently()
            return
        }

        // Give shizuku_server ~160ms to process onForegroundActivitiesChanged and deliver sendBinder
        handler.postDelayed({ finishSilently() }, 160L)
    }

    override fun onResume() {
        super.onResume()
        overridePendingTransition(0, 0)
        if (Shizuku.pingBinder()) {
            finishSilently()
        }
    }

    private fun finishSilently() {
        if (finishedOnce) return
        finishedOnce = true
        handler.removeCallbacksAndMessages(null)
        runCatching { Shizuku.removeBinderReceivedListener(binderListener) }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                finishAndRemoveTask()
            } else {
                finish()
            }
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { Shizuku.removeBinderReceivedListener(binderListener) }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ShizukuBootstrapAct"
        private const val EXTRA_TRIGGER_ACTION = "extra_trigger_action"

        fun createIntent(context: Context, triggerAction: String): Intent =
            Intent(context, ShizukuBootstrapActivity::class.java).apply {
                putExtra(EXTRA_TRIGGER_ACTION, triggerAction)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }

        /**
         * Attempts to silently launch [ShizukuBootstrapActivity] so `shizuku_server` sees
         * `onForegroundActivitiesChanged(pid, uid, true)` and immediately pushes its binder.
         */
        fun tryLaunch(context: Context, triggerAction: String): Boolean {
            if (Shizuku.pingBinder()) return true
            val pm = context.getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isInteractive) {
                return false
            }
            return runCatching {
                val appCtx = context.applicationContext ?: context
                appCtx.startActivity(createIntent(appCtx, triggerAction))
                Log.i(TAG, "Launched silent ShizukuBootstrapActivity for $triggerAction")
                true
            }.getOrElse { t ->
                Log.d(TAG, "Silent ShizukuBootstrapActivity launch skipped (${t.javaClass.simpleName}): canDrawOverlays=${
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
                }")
                false
            }
        }
    }
}
