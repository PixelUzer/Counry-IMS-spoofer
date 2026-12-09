package com.riteldevelopment.carriertestoverride

import android.content.Context
import android.os.Build
import android.telephony.CarrierConfigManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import com.riteldevelopment.carriertestoverride.data.FirmwareProfile
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Direct-Boot-safe persistent background event logger.
 *
 * Writes every foreground and background operation (boot restore, Airplane Mode hold,
 * Root/Shizuku execution, CarrierConfig tweaks, Watchdog checks/heals, SIM reads, errors)
 * to device-protected storage so logs are captured even during `LOCKED_BOOT_COMPLETED`
 * before screen unlock and survive across reboots.
 */
object AppLogger {

    private const val LOG_DIR = "logs"
    private const val LOG_FILE = "country_ims.log"
    private const val BACKUP_LOG_FILE = "country_ims.log.1"
    private const val MAX_FILE_BYTES = 512 * 1024L

    private val lock = Any()

    @Volatile
    private var logDir: File? = null

    data class LogStats(
        val fileSizeBytes: Long,
        val lineCount: Int,
    )

    fun init(context: Context) {
        if (logDir != null) return
        synchronized(lock) {
            if (logDir != null) return
            val appCtx = context.applicationContext ?: context
            val dpCtx = runCatching {
                if (appCtx.isDeviceProtectedStorage) appCtx
                else appCtx.createDeviceProtectedStorageContext() ?: appCtx
            }.getOrDefault(appCtx)
            val dir = File(dpCtx.filesDir, LOG_DIR)
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                logDir = dir
            }
        }
    }

    @JvmStatic
    fun i(tag: String, message: String) {
        Log.i(tag, message)
        append("I", tag, message, null)
    }

    @JvmStatic
    fun w(tag: String, message: String, throwable: Throwable? = null) {
        if (throwable != null) Log.w(tag, message, throwable) else Log.w(tag, message)
        append("W", tag, message, throwable)
    }

    @JvmStatic
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        if (throwable != null) Log.e(tag, message, throwable) else Log.e(tag, message)
        append("E", tag, message, throwable)
    }

    private fun resolveDir(context: Context? = null): File? {
        logDir?.let { return it }
        val ctx = context ?: runCatching { App.instance }.getOrNull() ?: return null
        init(ctx)
        return logDir
    }

    private fun append(level: String, tag: String, message: String, throwable: Throwable?) {
        val dir = resolveDir() ?: return
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val line = buildString {
            append(timestamp)
            append(" [").append(level).append("] [").append(tag).append("] ")
            append(message.replace("\r\n", "\n").replace("\n", " | "))
            if (throwable != null) {
                append(" :: ").append(throwable.javaClass.simpleName)
                val errMsg = throwable.message
                if (!errMsg.isNullOrBlank()) {
                    append(": ").append(errMsg.replace("\r\n", "\n").replace("\n", " | "))
                }
            }
            append('\n')
        }
        synchronized(lock) {
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, LOG_FILE)
                if (file.exists() && file.length() >= MAX_FILE_BYTES) {
                    val backup = File(dir, BACKUP_LOG_FILE)
                    if (backup.exists()) backup.delete()
                    file.renameTo(backup)
                }
                FileOutputStream(file, true).use { fos ->
                    OutputStreamWriter(fos, StandardCharsets.UTF_8).use { writer ->
                        writer.write(line)
                        writer.flush()
                    }
                }
            }
        }
    }

    fun stats(context: Context): LogStats {
        val dir = resolveDir(context) ?: return LogStats(0L, 0)
        synchronized(lock) {
            val backup = File(dir, BACKUP_LOG_FILE)
            val current = File(dir, LOG_FILE)
            var size = 0L
            var lines = 0
            for (f in listOf(backup, current)) {
                if (!f.exists()) continue
                size += f.length()
                lines += runCatching {
                    f.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                        var count = 0
                        while (reader.readLine() != null) count++
                        count
                    }
                }.getOrDefault(0)
            }
            return LogStats(size, lines)
        }
    }

    fun readRecentLogs(context: Context, maxChars: Int = 100_000): String {
        val dir = resolveDir(context) ?: return "(лог пуст)"
        synchronized(lock) {
            val combined = StringBuilder()
            val backup = File(dir, BACKUP_LOG_FILE)
            val current = File(dir, LOG_FILE)
            for (f in listOf(backup, current)) {
                if (!f.exists()) continue
                runCatching {
                    combined.append(f.readText(StandardCharsets.UTF_8))
                }
            }
            if (combined.isEmpty()) return "(лог пока пуст — события появятся автоматически)"
            return if (combined.length <= maxChars) {
                combined.toString()
            } else {
                "... (обрезано, показаны последние $maxChars символов) ...\n" +
                    combined.substring(combined.length - maxChars)
            }
        }
    }

    fun clear(context: Context) {
        val dir = resolveDir(context) ?: return
        synchronized(lock) {
            runCatching { File(dir, LOG_FILE).delete() }
            runCatching { File(dir, BACKUP_LOG_FILE).delete() }
        }
        i("AppLogger", "Log cleared by user")
    }

    /**
     * Builds a comprehensive diagnostic report containing device/ROM metadata, saved configuration,
     * live raw TelephonyManager / SystemProperties / CarrierConfig snapshot for every SIM slot,
     * and the full persistent event log.
     */
    fun buildFullReport(context: Context): String {
        val appCtx = context.applicationContext ?: context
        val dpCtx = runCatching {
            if (appCtx.isDeviceProtectedStorage) appCtx
            else appCtx.createDeviceProtectedStorageContext() ?: appCtx
        }.getOrDefault(appCtx)
        val store = OverrideStore(dpCtx)
        val fw = FirmwareProfile.detect()
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

        val sb = StringBuilder()
        sb.append("=== Country IMS Background Diagnostic Log ===\n")
        sb.append("Generated: ").append(now).append('\n')
        sb.append("App: ").append(BuildConfig.APPLICATION_ID)
            .append(" v").append(BuildConfig.VERSION_NAME)
            .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" | Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Build: ").append(Build.DISPLAY).append(" | ROM: ").append(fw.summaryLabel()).append('\n')
        sb.append("Mode: ").append(store.privilegeMode())
            .append(" | autoRestoreOnBoot=").append(store.autoRestoreOnBoot())
            .append(" | bootRadioHold=").append(store.bootRadioHoldEnabled())
            .append(" | watchdog=").append(store.spoofWatchdogEnabled())
            .append(" | preserveApn=").append(store.preserveApnMode())
            .append(" | spoofNetOpRoot=").append(store.spoofNetworkOperatorRoot())
            .append(" | overrideActive=").append(store.isOverrideActive())
            .append(" | imsActive=").append(store.isImsActive()).append('\n')
        sb.append("Tweaks: inflate5Bars=").append(store.inflateSignalStrength())
            .append(" | forceLtePlus=").append(store.forceLtePlusAggregation())
            .append(" | honestNetSignal=").append(store.honestNetworkAndSignal()).append('\n')

        val saved = store.loadAllActiveDisguises()
        sb.append("Saved disguises (").append(saved.size).append("):\n")
        for (d in saved) {
            sb.append("  slot=").append(d.slotIndex)
                .append(" subId=").append(d.subId)
                .append(" mccMnc=").append(d.mccMnc)
                .append(" iso=").append(d.countryIso)
                .append(" carrier=").append(d.carrierName)
                .append(" simLayer=").append(d.simIdentity)
                .append(" countryLayer=").append(d.appCountry)
                .append(" rename=").append(d.carrierNameOverride).append('\n')
        }

        sb.append("Live raw Telephony / SystemProperties / CarrierConfig:\n")
        sb.append(readLiveTelephonySnapshot(appCtx))
        sb.append("\n=== Event Log ===\n")
        sb.append(readRecentLogs(appCtx, maxChars = 150_000))
        return sb.toString()
    }

    fun readLiveTelephonySnapshot(context: Context): String {
        val sb = StringBuilder()
        val propNum = readSystemProp("gsm.sim.operator.numeric")
        val propIso = readSystemProp("gsm.sim.operator.iso-country")
        val propAlpha = readSystemProp("gsm.sim.operator.alpha")
        val netNum = readSystemProp("gsm.operator.numeric")
        val netIso = readSystemProp("gsm.operator.iso-country")
        sb.append("  props: sim.numeric=[").append(propNum)
            .append("] sim.iso=[").append(propIso)
            .append("] sim.alpha=[").append(propAlpha)
            .append("] net.numeric=[").append(netNum)
            .append("] net.iso=[").append(netIso).append("]\n")

        val tm = context.getSystemService(TelephonyManager::class.java)
        val sm = context.getSystemService(SubscriptionManager::class.java)
        val ccm = context.getSystemService(CarrierConfigManager::class.java)
        for (slot in 0..1) {
            val subId = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SubscriptionManager.getSubscriptionId(slot)
                } else {
                    @Suppress("DEPRECATION")
                    sm?.getSubscriptionIds(slot)?.firstOrNull()
                        ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
                }
            }.getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            val state = runCatching { tm?.getSimState(slot) ?: TelephonyManager.SIM_STATE_UNKNOWN }
                .getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN)
            if (!SubscriptionManager.isValidSubscriptionId(subId)) {
                sb.append("  slot=").append(slot).append(" subId=INVALID state=").append(state).append('\n')
                continue
            }
            val subTm = runCatching { tm?.createForSubscriptionId(subId) }.getOrNull()
            val tmNum = runCatching { subTm?.simOperator.orEmpty() }.getOrDefault("")
            val tmIso = runCatching { subTm?.simCountryIso.orEmpty() }.getOrDefault("")
            val tmName = runCatching { subTm?.simOperatorName.orEmpty() }.getOrDefault("")
            val tmNetNum = runCatching { subTm?.networkOperator.orEmpty() }.getOrDefault("")
            val tmNetIso = runCatching { subTm?.networkCountryIso.orEmpty() }.getOrDefault("")
            val cfgSummary = runCatching {
                val cfg = ccm?.getConfigForSubId(subId)
                if (cfg == null) {
                    "cfg=null"
                } else {
                    "inflate5Bars=${cfg.getBoolean(CarrierConfigBridge.KEY_INFLATE_SIGNAL_STRENGTH, false)}" +
                        " show4gFor3g=${cfg.getBoolean(CarrierConfigBridge.KEY_SHOW_4G_FOR_3G_DATA_ICON, true)}" +
                        " hideLtePlus=${cfg.getBoolean(CarrierConfigBridge.KEY_HIDE_LTE_PLUS_DATA_ICON, true)}" +
                        " isoOverride=${cfg.getString("sim_country_iso_override_string", "")}" +
                        " carrierOverride=${cfg.getBoolean("carrier_name_override_bool", false)}:${cfg.getString("carrier_name_string", "")}" +
                        " 5gIcon=${cfg.getString(CarrierConfigBridge.KEY_5G_ICON_CONFIGURATION, "")}"
                }
            }.getOrElse { "cfgErr=${it.javaClass.simpleName}" }
            sb.append("  slot=").append(slot)
                .append(" subId=").append(subId)
                .append(" state=").append(state)
                .append(" tm.simOp=[").append(tmNum)
                .append("] tm.iso=[").append(tmIso)
                .append("] tm.name=[").append(tmName)
                .append("] tm.netOp=[").append(tmNetNum)
                .append("] tm.netIso=[").append(tmNetIso)
                .append("] | ").append(cfgSummary).append('\n')
        }
        return sb.toString()
    }

    private fun readSystemProp(key: String): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        val get = sp.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")
}
