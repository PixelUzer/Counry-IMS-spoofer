package com.riteldevelopment.carriertestoverride

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider

/**
 * Ultra-lightweight 1x1 transparent, zero-animation Activity running in `:shizuku_poke`
 * used ONLY in Shizuku mode when `Shizuku.pingBinder()` is `false`.
 *
 * Why `:shizuku_poke` runs in a separate process and terminates on finish:
 * 1. On Android 14/15/16, `shizuku_server`'s startup `sendBinderToClient()` fails because
 *    `getInstalledPackagesNoThrow()` returns an empty list (RikkaApps/Shizuku #1988).
 * 2. `shizuku_server` (`BinderSender.java`) ONLY sends its binder when
 *    `IProcessObserver.onForegroundActivitiesChanged(pid, uid, true)` fires AND `!PID_LIST.contains(pid)`.
 * 3. If `MainActivity` is already open on screen waiting for Shizuku to start after reboot,
 *    `MainActivity`'s PID either already fired `onForegroundActivitiesChanged` before `shizuku_server`
 *    started or is not transitioning from `false` -> `true`.
 * 4. By launching `ShizukuBootstrapActivity` in `:shizuku_poke` for ~90ms and killing `:shizuku_poke`
 *    on finish, every pulse spawns a brand-new `pid` not in `PID_LIST`. `shizuku_server` sees
 *    `onForegroundActivitiesChanged(newPid, uid, true)` and immediately calls `sendBinder(uid, newPid)`,
 *    which delivers the binder to `ShizukuProvider` in our main process (`MainActivity`)!
 */
class ShizukuBootstrapActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var finishedOnce = false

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

        // Request binder from the main process's ShizukuProvider after shizuku_server delivers it
        handler.postDelayed({
            runCatching {
                ShizukuProvider.requestBinderForNonProviderProcess(applicationContext)
            }
        }, 45L)

        // Close after 95ms so the user never perceives any focus interruption
        handler.postDelayed({ finishSilently() }, 95L)
    }

    override fun onResume() {
        super.onResume()
        overridePendingTransition(0, 0)
    }

    private fun finishSilently() {
        if (finishedOnce) return
        finishedOnce = true
        handler.removeCallbacksAndMessages(null)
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
        super.onDestroy()
        // Terminate :shizuku_poke so the next pulse gets a brand-new PID not in shizuku_server's PID_LIST
        Process.killProcess(Process.myPid())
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
         * Launches [ShizukuBootstrapActivity] in `:shizuku_poke` so `shizuku_server` sees a fresh
         * `onForegroundActivitiesChanged(newPid, uid, true)` and pushes its binder to `ShizukuProvider`
         * in our main process.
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
                Log.i(TAG, "Pulsed :shizuku_poke ShizukuBootstrapActivity for $triggerAction")
                true
            }.getOrElse { t ->
                Log.d(TAG, "Silent ShizukuBootstrapActivity pulse skipped (${t.javaClass.simpleName}): canDrawOverlays=${
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
                }")
                false
            }
        }
    }
}
