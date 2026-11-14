package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Which privileged execution backend the user prefers.
 *
 * - [AUTO]: Prefers direct Root Manager (`Magisk` / `KernelSU` / `APatch`) via native `su` when available or when Shizuku is not running.
 * - [ROOT]: Uses Root (`su` via native `ProcessBuilder`) exclusively, completely bypassing Shizuku.
 * - [SHIZUKU]: Uses Shizuku UserService exclusively.
 */
enum class PrivilegeMode {
    AUTO,
    ROOT,
    SHIZUKU,
}

/** Detected Root Manager implementation on the device. */
enum class RootManagerKind(val label: String, val packageName: String?) {
    MAGISK("Magisk", "com.topjohnwu.magisk"),
    KERNEL_SU("KernelSU", "me.weishu.kernelsu"),
    APATCH("APatch", "me.bmax.apatch"),
    GENERIC_SU("Root (su)", null),
}

sealed interface RootStatus {
    data object NotAvailable : RootStatus
    data class Available(
        val manager: RootManagerKind,
        val version: String,
        val granted: Boolean,
    ) : RootStatus
    data class Denied(val manager: RootManagerKind) : RootStatus
}

/**
 * Pure native Android Root controller using Kotlin Coroutines + `ProcessBuilder("su", "-c", "id")`
 * without third-party root libraries so Magisk, KernelSU, and APatch immediately display the
 * system superuser grant dialog for this app's UID.
 */
class RootController(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow<RootStatus>(RootStatus.NotAvailable)
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    /**
     * Passive status check that does NOT spawn `su`.
     */
    fun refreshStatusPassive() {
        val managerKind = detectManagerKind(cachedSuVersion)
        if (nativeRootGranted) {
            _status.value = RootStatus.Available(
                manager = managerKind,
                version = cachedSuVersion.ifEmpty { managerKind.label },
                granted = true,
            )
            return
        }
        _status.value = RootStatus.Available(
            manager = managerKind,
            version = managerKind.label,
            granted = false,
        )
    }

    /**
     * Updates cached Root status from the native `requestRootAccess()` check launched in `MainActivity`.
     */
    fun applyNativeRootResult(granted: Boolean) {
        nativeRootGranted = granted
        val managerKind = detectManagerKind(cachedSuVersion)
        _status.value = if (granted) {
            RootStatus.Available(
                manager = managerKind,
                version = cachedSuVersion.ifEmpty { managerKind.label },
                granted = true,
            )
        } else {
            RootStatus.Denied(managerKind)
        }
    }

    fun refreshStatus() {
        refreshStatusPassive()
    }

    /**
     * Native root request on `Dispatchers.IO` using `ProcessBuilder("su", "-c", "id").start()`,
     * reading `inputStream`, waiting via `process.waitFor()`, and verifying `exitValue() == 0`
     * and `output.contains("uid=0")`.
     */
    suspend fun requestRootAccess(): Boolean = withContext(io) {
        val granted = try {
            val process = ProcessBuilder("su", "-c", "id").start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            process.exitValue() == 0 && output.contains("uid=0")
        } catch (e: IOException) {
            false
        } catch (e: Exception) {
            false
        }

        nativeRootGranted = granted
        val verOut = if (granted) {
            try {
                val verProcess = ProcessBuilder("su", "-c", "su -v").start()
                val verText = verProcess.inputStream.bufferedReader().use { it.readText() }.trim()
                verProcess.waitFor()
                verText.lineSequence().firstOrNull()?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }
        } else {
            ""
        }
        if (verOut.isNotEmpty()) {
            cachedSuVersion = verOut
        }
        val managerKind = detectManagerKind(verOut)
        _status.value = if (granted) {
            RootStatus.Available(
                manager = managerKind,
                version = verOut.ifEmpty { managerKind.label },
                granted = true,
            )
        } else {
            RootStatus.Denied(managerKind)
        }
        granted
    }

    /**
     * Invokes native `requestRootAccess()` from UI button click and returns the result on the main thread.
     */
    fun requestRootInteractive(onResult: (Boolean, String) -> Unit) {
        scope.launch {
            val granted = requestRootAccess()
            val currentStatus = _status.value
            val message = when (currentStatus) {
                is RootStatus.Available ->
                    if (currentStatus.granted) {
                        "Root (su) активен: uid=0 · ${currentStatus.manager.label} (${currentStatus.version})"
                    } else {
                        "Отказ в доступе Root: разрешите запрос для Country IMS settings в Magisk / KernelSU / APatch."
                    }
                is RootStatus.Denied ->
                    "Отказ в доступе Root (${currentStatus.manager.label}). Проверьте список суперпользователя в Magisk / KernelSU / APatch."
                RootStatus.NotAvailable ->
                    "Бинарный файл su не найден или доступ отклонён."
            }
            mainHandler.post {
                onResult(granted, message)
            }
        }
    }

    fun bindRootService(): ICarrierOverrideService {
        if (!nativeRootGranted) {
            val grantedNow = try {
                val process = ProcessBuilder("su", "-c", "id").start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                process.exitValue() == 0 && output.contains("uid=0")
            } catch (e: IOException) {
                false
            } catch (e: Exception) {
                false
            }
            nativeRootGranted = grantedNow
            if (!grantedNow) {
                throw OverrideException(R.string.error_root_not_granted)
            }
        }
        return RootCarrierOverrideService(appContext)
    }

    private fun detectManagerKind(suVersionOutput: String): RootManagerKind {
        val normalized = suVersionOutput.uppercase()
        return when {
            normalized.contains("MAGISK") || isManagerInstalled(RootManagerKind.MAGISK) ->
                RootManagerKind.MAGISK
            normalized.contains("KERNELSU") || isManagerInstalled(RootManagerKind.KERNEL_SU) ->
                RootManagerKind.KERNEL_SU
            normalized.contains("APATCH") || isManagerInstalled(RootManagerKind.APATCH) ->
                RootManagerKind.APATCH
            else -> RootManagerKind.GENERIC_SU
        }
    }

    private fun isManagerInstalled(kind: RootManagerKind): Boolean {
        val packagesToCheck = when (kind) {
            RootManagerKind.MAGISK -> listOf(
                "com.topjohnwu.magisk",
                "io.github.vvb2060.magisk",
                "io.github.huskydg.magisk",
            )
            RootManagerKind.KERNEL_SU -> listOf(
                "me.weishu.kernelsu",
                "com.rifsxd.ksunext",
            )
            RootManagerKind.APATCH -> listOf(
                "me.bmax.apatch",
                "bmax.apatch",
            )
            RootManagerKind.GENERIC_SU -> emptyList()
        }
        return packagesToCheck.any { pkg ->
            runCatching {
                appContext.packageManager.getPackageInfo(pkg, 0) != null
            }.getOrDefault(false)
        }
    }

    companion object {
        @Volatile
        internal var nativeRootGranted: Boolean = false

        @Volatile
        private var cachedSuVersion: String = ""

        @JvmStatic
        fun ensureShellInitialized() {
            // Native ProcessBuilder("su", "-c", ...) is used directly without third-party shell wrappers.
        }

        private val SU_PATHS = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/debug_ramdisk/su",
            "/sbin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )

        fun findSuBinary(): String? = SU_PATHS.firstOrNull { path ->
            runCatching { File(path).exists() }.getOrDefault(false)
        }

        /**
         * Executes commands natively via `ProcessBuilder("su", "-c", joinedCommand)`.
         */
        internal fun execRootShell(vararg commands: String): CommandResult {
            val joinedCommand = commands.joinToString("\n")
            return try {
                val process = ProcessBuilder("su", "-c", joinedCommand)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                process.waitFor()
                val code = process.exitValue()
                if (code == 0) {
                    nativeRootGranted = true
                }
                CommandResult(
                    exitCode = code,
                    output = output,
                    isSuccess = code == 0,
                )
            } catch (e: IOException) {
                CommandResult(
                    exitCode = -1,
                    output = "IOException: ${e.message.orEmpty()}",
                    isSuccess = false,
                )
            } catch (e: Exception) {
                CommandResult(
                    exitCode = -1,
                    output = "${e.javaClass.simpleName}: ${e.message.orEmpty()}",
                    isSuccess = false,
                )
            }
        }
    }

    internal data class CommandResult(
        val exitCode: Int,
        val output: String,
        val isSuccess: Boolean,
    )
}

/**
 * Implementation of [ICarrierOverrideService] that runs every operation directly under Root (`su`)
 * via native [RootController.execRootShell] invoking [RuntimeProbe], `am instrument`, `cmd phone`, and `service call`.
 */
private class RootCarrierOverrideService(context: Context) : ICarrierOverrideService {
    private val appContext = context.applicationContext

    override fun asBinder(): IBinder? = null

    override fun destroy() = Unit

    override fun inspectRuntime(): String =
        execProbe("sim-probe")

    override fun applyRegionOverride(
        subId: Int,
        mccMnc: String?,
        imsi: String?,
        carrierName: String?,
        countryIso: String?,
        overrideSimIdentity: Boolean,
        overrideAppCountry: Boolean,
        overrideCarrierName: Boolean,
    ): String = execProbe(
        "apply-full",
        subId.toString(),
        argOrDash(mccMnc),
        argOrDash(imsi),
        argOrDash(carrierName),
        argOrDash(countryIso),
        overrideSimIdentity.toString(),
        overrideAppCountry.toString(),
        overrideCarrierName.toString(),
    )

    override fun restoreTransient(
        subId: Int,
        originalMccMnc: String?,
        originalSpn: String?,
        originalCountryIso: String?,
        originalDisplayName: String?,
        originalDisplayNameSource: Int,
        networkWasLive: Boolean,
        restoreSimIdentity: Boolean,
        clearAppCountry: Boolean,
    ): String = execProbe(
        "restore-full",
        subId.toString(),
        argOrDash(originalMccMnc),
        argOrDash(originalSpn),
        argOrDash(originalCountryIso),
        argOrDash(originalDisplayName),
        originalDisplayNameSource.toString(),
        networkWasLive.toString(),
        restoreSimIdentity.toString(),
        clearAppCountry.toString(),
    )

    override fun clearAllCarrierConfigOverrides(subId: Int): String =
        execProbe("country-clear-all", subId.toString())

    override fun refreshTargetApps(packages: Array<out String>?, wipeMode: Int, relaunch: Boolean): String {
        val joined = packages?.joinToString(",")?.ifEmpty { "-" } ?: "-"
        return execProbe("refresh-apps", joined, wipeMode.toString(), relaunch.toString())
    }

    override fun readDisplayName(subId: Int): Array<String>? {
        val out = execProbe("display-read-raw", subId.toString()).trim()
        if (out.isEmpty() || out.startsWith("ERROR:") || out == "<null>") return null
        val splitIndex = out.lastIndexOf('|')
        if (splitIndex <= 0) return null
        return arrayOf(out.substring(0, splitIndex), out.substring(splitIndex + 1))
    }

    override fun readSimFingerprint(subId: Int): String? {
        val out = execProbe("sim-fingerprint-raw", subId.toString()).trim()
        return out.takeIf { it.isNotEmpty() && !it.startsWith("<") && !it.startsWith("ERROR:") }
    }

    private fun execProbe(vararg probeArgs: String): String {
        val apkPath = appContext.applicationInfo.sourceDir
        val escapedArgs = probeArgs.joinToString(" ") { shellEscape(it) }
        val cmd = "CLASSPATH=${shellEscape(apkPath)} /system/bin/app_process /system/bin " +
            "${RuntimeProbe::class.java.name} $escapedArgs"
        val res = RootController.execRootShell(cmd)
        if (!res.isSuccess && res.output.isEmpty()) {
            return "ERROR: Root su failed with code ${res.exitCode}"
        }
        return res.output.trim()
    }

    private fun argOrDash(value: String?): String =
        if (value.isNullOrBlank()) "-" else value

    private fun shellEscape(arg: String): String =
        "'" + arg.replace("'", "'\\''") + "'"
}
