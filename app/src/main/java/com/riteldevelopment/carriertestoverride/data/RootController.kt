package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.os.IBinder
import com.riteldevelopment.carriertestoverride.BuildConfig
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * Which privileged execution backend the user prefers.
 *
 * - [AUTO]: Prefers direct Root Manager (`Magisk` / `KernelSU` / `APatch`) via `libsu` when available or when Shizuku is not running.
 * - [ROOT]: Uses Root (`su` via `libsu`) exclusively, completely bypassing Shizuku.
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
    APATCH("APatch", "bmax.apatch"),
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
 * Direct Root Manager controller powered by official `com.github.topjohnwu.libsu:core:6.0.0`
 * (Magisk, KernelSU, APatch) that executes privileged telephony, CarrierConfig, `am instrument`,
 * `cmd phone`, and `service call` operations as `uid=0` via `Shell.cmd(...).exec()`.
 */
class RootController(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
    private val _status = MutableStateFlow<RootStatus>(RootStatus.NotAvailable)
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    init {
        ensureShellInitialized()
    }

    /**
     * Passive status check that does NOT spawn `su` or call `Shell.getShell()`.
     * Safe to call before the Activity window has focus so Magisk never silently blocks the prompt.
     */
    fun refreshStatusPassive() {
        ensureShellInitialized()
        val cachedShell = runCatching { Shell.getCachedShell() }.getOrNull()
        if (cachedShell != null && cachedShell.isRoot) {
            val managerKind = detectManagerKind("")
            _status.value = RootStatus.Available(
                manager = managerKind,
                version = managerKind.label,
                granted = true,
            )
            return
        }
        val hasBinaryOrManager = findSuBinary() != null ||
            isManagerInstalled(RootManagerKind.MAGISK) ||
            isManagerInstalled(RootManagerKind.KERNEL_SU) ||
            isManagerInstalled(RootManagerKind.APATCH)

        if (!hasBinaryOrManager) {
            _status.value = RootStatus.NotAvailable
            return
        }
        val managerKind = detectManagerKind("")
        _status.value = RootStatus.Available(
            manager = managerKind,
            version = managerKind.label,
            granted = false,
        )
    }

    fun refreshStatus() {
        ensureShellInitialized()
        val cachedShell = runCatching { Shell.getCachedShell() }.getOrNull()
        if (cachedShell != null && !cachedShell.isRoot) {
            runCatching { cachedShell.close() }
        }
        val cachedGrant = Shell.isAppGrantedRoot()
        val hasBinaryOrManager = findSuBinary() != null ||
            isManagerInstalled(RootManagerKind.MAGISK) ||
            isManagerInstalled(RootManagerKind.KERNEL_SU) ||
            isManagerInstalled(RootManagerKind.APATCH)

        if (cachedGrant == true) {
            val verResult = Shell.cmd("su -v").exec()
            val verLine = verResult.out.firstOrNull()?.trim().orEmpty()
            val managerKind = detectManagerKind(verLine)
            _status.value = RootStatus.Available(
                manager = managerKind,
                version = verLine.ifEmpty { managerKind.label },
                granted = true,
            )
            return
        }

        if (!hasBinaryOrManager && cachedGrant == false) {
            _status.value = RootStatus.NotAvailable
            return
        }

        val managerKind = detectManagerKind("")
        _status.value = RootStatus.Available(
            manager = managerKind,
            version = managerKind.label,
            granted = cachedGrant == true,
        )
    }

    /**
     * Explicitly triggers the Magisk / KernelSU / APatch root request dialog via `Shell.getShell { shell -> ... }`.
     * Before calling `Shell.getShell`, checks `Shell.getCachedShell()` and closes it if `isRoot == false`
     * so `libsu` spawns a fresh `su` process and triggers the Magisk popup window.
     */
    fun requestRootInteractive(onResult: (Boolean, String) -> Unit) {
        ensureShellInitialized()
        try {
            if (Shell.getCachedShell()?.isRoot == false) {
                runCatching { Shell.getCachedShell()?.close() }
            }
            Shell.getShell { shell ->
                val isRoot = shell.isRoot
                val verOut = if (isRoot) {
                    Shell.cmd("id", "su -v").exec().out.joinToString(" | ").trim()
                } else {
                    ""
                }
                val managerKind = detectManagerKind(verOut)
                if (isRoot) {
                    _status.value = RootStatus.Available(
                        manager = managerKind,
                        version = verOut.ifEmpty { managerKind.label },
                        granted = true,
                    )
                    onResult(
                        true,
                        "Root (su) активен: shell.isRoot = true · ${managerKind.label} ($verOut)"
                    )
                } else {
                    runCatching { shell.close() }
                    _status.value = RootStatus.Denied(managerKind)
                    onResult(
                        false,
                        "Отказ в доступе Root: shell.isRoot = false (status=${shell.status}). Разрешите доступ в Magisk / KernelSU / APatch."
                    )
                }
            }
        } catch (t: Throwable) {
            val managerKind = detectManagerKind("")
            _status.value = RootStatus.Denied(managerKind)
            onResult(
                false,
                "Ошибка вызова Shell.getShell: ${t.javaClass.simpleName}: ${t.message.orEmpty()}"
            )
        }
    }

    suspend fun requestRootAccess(): Boolean = withContext(io) {
        ensureShellInitialized()
        if (Shell.getCachedShell()?.isRoot == false) {
            runCatching { Shell.getCachedShell()?.close() }
        }
        val granted = suspendCancellableCoroutine<Boolean> { continuation ->
            try {
                Shell.getShell { shell ->
                    val isRoot = shell.isRoot
                    if (!isRoot) {
                        runCatching { shell.close() }
                    }
                    if (continuation.isActive) {
                        continuation.resume(isRoot)
                    }
                }
            } catch (_: Throwable) {
                if (continuation.isActive) {
                    continuation.resume(false)
                }
            }
        }
        val verOut = if (granted) {
            Shell.cmd("su -v").exec().out.firstOrNull()?.trim().orEmpty()
        } else {
            ""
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

    fun bindRootService(): ICarrierOverrideService {
        ensureShellInitialized()
        if (Shell.getCachedShell()?.isRoot == false) {
            runCatching { Shell.getCachedShell()?.close() }
        }
        val shell = Shell.getShell()
        if (!shell.isRoot) {
            runCatching { shell.close() }
            throw OverrideException(R.string.error_root_not_granted)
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
        val pkg = kind.packageName ?: return false
        return runCatching {
            appContext.packageManager.getPackageInfo(pkg, 0) != null
        }.getOrDefault(false)
    }

    companion object {
        @Volatile
        private var shellConfigured = false

        @JvmStatic
        @Synchronized
        fun ensureShellInitialized() {
            if (shellConfigured) return
            shellConfigured = true
            runCatching {
                Shell.enableVerboseLogging = BuildConfig.DEBUG
                // Clean Shell.Builder.create() without FLAG_MOUNT_MASTER so Magisk never silently
                // rejects the request before showing the superuser grant popup.
                Shell.setDefaultBuilder(
                    Shell.Builder.create()
                        .setTimeout(35)
                )
            }
        }

        private val SU_PATHS = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )

        fun findSuBinary(): String? = SU_PATHS.firstOrNull { path ->
            runCatching { File(path).exists() }.getOrDefault(false)
        }

        /**
         * Executes commands through `libsu`'s `Shell.cmd(...).exec()`.
         */
        internal fun execRootShell(vararg commands: String): CommandResult {
            ensureShellInitialized()
            if (Shell.getCachedShell()?.isRoot == false) {
                runCatching { Shell.getCachedShell()?.close() }
            }
            return try {
                val result = Shell.cmd(*commands).exec()
                val combined = (result.out + result.err).joinToString("\n").trim()
                CommandResult(
                    exitCode = result.code,
                    output = combined,
                    isSuccess = result.isSuccess,
                )
            } catch (t: Throwable) {
                CommandResult(
                    exitCode = -1,
                    output = "${t.javaClass.simpleName}: ${t.message.orEmpty()}",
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
 * via `libsu` (`Shell.cmd(...).exec()`) invoking [RuntimeProbe], `am instrument`, `cmd phone`, and `service call`.
 */
private class RootCarrierOverrideService(context: Context) : ICarrierOverrideService {
    private val appContext = context.applicationContext

    override fun asBinder(): IBinder? = null

    override fun destroy() {
        // Managed by libsu shared root session.
    }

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
            return "ERROR: Root Shell.cmd failed with code ${res.exitCode}"
        }
        return res.output.trim()
    }

    private fun argOrDash(value: String?): String =
        if (value.isNullOrBlank()) "-" else value

    private fun shellEscape(arg: String): String =
        "'" + arg.replace("'", "'\\''") + "'"
}
