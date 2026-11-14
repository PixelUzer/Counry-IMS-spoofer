package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.riteldevelopment.carriertestoverride.BuildConfig
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Which privileged execution backend the user prefers.
 *
 * - [AUTO]: Prefers direct Root Manager (`Magisk` / `KernelSU` / `APatch`) via `su` / `libsu` when available or when Shizuku is not running.
 * - [ROOT]: Uses Root (`su` via `libsu` + direct `su -c`) exclusively, completely bypassing Shizuku.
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
 * Direct Root Manager controller powered by `com.github.topjohnwu.libsu:core:6.0.0`
 * and direct `ProcessBuilder("su", "-c", ...)` handshake so Magisk, Magisk Alpha/Kitsune,
 * KernelSU, and APatch reliably display the Superuser grant dialog on first request.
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
        if ((cachedShell != null && cachedShell.isRoot) || directSuVerified) {
            val managerKind = detectManagerKind(cachedSuVersion)
            _status.value = RootStatus.Available(
                manager = managerKind,
                version = cachedSuVersion.ifEmpty { managerKind.label },
                granted = true,
            )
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
        val cachedGrant = Shell.isAppGrantedRoot() == true || directSuVerified
        if (cachedGrant) {
            val verResult = execRootShell("su -v")
            val verLine = verResult.output.lineSequence().firstOrNull()?.trim().orEmpty()
            if (verLine.isNotEmpty()) cachedSuVersion = verLine
            val managerKind = detectManagerKind(verLine)
            _status.value = RootStatus.Available(
                manager = managerKind,
                version = verLine.ifEmpty { managerKind.label },
                granted = true,
            )
            return
        }

        val managerKind = detectManagerKind("")
        _status.value = RootStatus.Available(
            manager = managerKind,
            version = managerKind.label,
            granted = false,
        )
    }

    /**
     * Explicitly triggers the Magisk / KernelSU / APatch root request dialog on a background thread
     * using serialized `requestRootAccess()` and posts the result back on the main thread.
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
                    "Отказ в доступе Root (${currentStatus.manager.label}). Откройте Magisk и проверьте раздел Суперпользователь."
                RootStatus.NotAvailable ->
                    "Бинарный файл su не ответил. Убедитесь, что Magisk / KernelSU / APatch установлен."
            }
            mainHandler.post {
                onResult(granted, message)
            }
        }
    }

    /**
     * Serialized Root request that guarantees Magisk receives the superuser request:
     * 1. Evicts any non-root cached `libsu` shell (`Shell.getCachedShell()?.close()`).
     * 2. Runs a clean direct `su -c id` process (`triggerMagiskSuPopup()`) which connects directly
     *    to `magiskd` without premature stdin writes, triggering Magisk's `SuRequestActivity` dialog.
     * 3. Initializes `libsu`'s shared root shell (`Shell.getShell()`) once Magisk grants access.
     */
    suspend fun requestRootAccess(): Boolean = withContext(io) {
        rootRequestMutex.withLock {
            ensureShellInitialized()
            val existingCached = runCatching { Shell.getCachedShell() }.getOrNull()
            if (existingCached != null && existingCached.isRoot) {
                directSuVerified = true
                val managerKind = detectManagerKind(cachedSuVersion)
                _status.value = RootStatus.Available(
                    manager = managerKind,
                    version = cachedSuVersion.ifEmpty { managerKind.label },
                    granted = true,
                )
                return@withLock true
            }
            if (existingCached != null && !existingCached.isRoot) {
                runCatching { existingCached.close() }
            }

            // Step 1: Direct su -c "id; su -v" handshake — reliably triggers Magisk's Superuser popup
            val directProbe = triggerMagiskSuPopup()

            // Step 2: Re-initialize libsu's global shell now that Magisk has finished the prompt
            if (runCatching { Shell.getCachedShell()?.isRoot }.getOrNull() == false) {
                runCatching { Shell.getCachedShell()?.close() }
            }
            val libsuShell = runCatching { Shell.getShell() }.getOrNull()
            val libsuGranted = libsuShell?.isRoot == true
            if (libsuShell != null && !libsuShell.isRoot) {
                runCatching { libsuShell.close() }
            }

            val granted = directProbe.granted || libsuGranted
            directSuVerified = granted
            val verOut = directProbe.versionOutput.ifEmpty {
                if (libsuGranted) {
                    runCatching {
                        Shell.cmd("su -v").exec().out.firstOrNull()?.trim().orEmpty()
                    }.getOrDefault("")
                } else {
                    ""
                }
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
    }

    fun bindRootService(): ICarrierOverrideService {
        ensureShellInitialized()
        if (runCatching { Shell.getCachedShell()?.isRoot }.getOrNull() == false) {
            runCatching { Shell.getCachedShell()?.close() }
        }
        val shell = runCatching { Shell.getShell() }.getOrNull()
        val hasRoot = (shell != null && shell.isRoot) || directSuVerified || triggerMagiskSuPopup().granted
        if (!hasRoot) {
            if (shell != null && !shell.isRoot) {
                runCatching { shell.close() }
            }
            throw OverrideException(R.string.error_root_not_granted)
        }
        directSuVerified = true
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
        private val rootRequestMutex = Mutex()

        @Volatile
        private var shellConfigured = false

        @Volatile
        private var directSuVerified = false

        @Volatile
        private var cachedSuVersion = ""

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

        private val SU_CANDIDATES = listOf(
            "su",
            "/system/bin/su",
            "/system/xbin/su",
            "/debug_ramdisk/su",
            "/sbin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )

        fun findSuBinary(): String? = SU_CANDIDATES.drop(1).firstOrNull { path ->
            runCatching { File(path).exists() }.getOrDefault(false)
        }

        internal data class DirectSuProbeResult(
            val granted: Boolean,
            val versionOutput: String,
        )

        /**
         * Directly executes `su -c "id; su -v"` without writing prematurely to stdin,
         * waiting up to 35 seconds for the user to approve the Magisk Superuser dialog.
         * Falls back to interactive `su` stdin if `-c` is not accepted by a custom su binary.
         */
        internal fun triggerMagiskSuPopup(): DirectSuProbeResult {
            for (suBin in SU_CANDIDATES) {
                try {
                    val process = ProcessBuilder(suBin, "-c", "id; su -v")
                        .redirectErrorStream(true)
                        .start()
                    val finished = process.waitFor(35, TimeUnit.SECONDS)
                    if (!finished) {
                        runCatching { process.destroyForcibly() }
                        continue
                    }
                    val output = runCatching {
                        process.inputStream.bufferedReader().readText().trim()
                    }.getOrDefault("")
                    if (output.contains("uid=0")) {
                        val verLine = output.lineSequence()
                            .map { it.trim() }
                            .firstOrNull { it.isNotEmpty() && !it.startsWith("uid=") }
                            .orEmpty()
                        return DirectSuProbeResult(granted = true, versionOutput = verLine)
                    }
                    // If su existed and ran but returned non-zero (user denied or Magisk rejected),
                    // also try interactive stdin once on the primary "su" binary.
                    if (suBin == "su") {
                        val interactive = tryInteractiveSuHandshake(suBin)
                        if (interactive.granted) return interactive
                    }
                } catch (_: Throwable) {
                    // Try next candidate path
                }
            }
            return DirectSuProbeResult(granted = false, versionOutput = "")
        }

        private fun tryInteractiveSuHandshake(suBin: String): DirectSuProbeResult {
            return try {
                val process = ProcessBuilder(suBin)
                    .redirectErrorStream(true)
                    .start()
                process.outputStream.bufferedWriter().use { writer ->
                    writer.write("id\n")
                    writer.write("su -v\n")
                    writer.write("exit\n")
                    writer.flush()
                }
                val finished = process.waitFor(35, TimeUnit.SECONDS)
                if (!finished) {
                    runCatching { process.destroyForcibly() }
                    return DirectSuProbeResult(granted = false, versionOutput = "")
                }
                val output = runCatching {
                    process.inputStream.bufferedReader().readText().trim()
                }.getOrDefault("")
                if (output.contains("uid=0")) {
                    val verLine = output.lineSequence()
                        .map { it.trim() }
                        .firstOrNull { it.isNotEmpty() && !it.startsWith("uid=") }
                        .orEmpty()
                    DirectSuProbeResult(granted = true, versionOutput = verLine)
                } else {
                    DirectSuProbeResult(granted = false, versionOutput = "")
                }
            } catch (_: Throwable) {
                DirectSuProbeResult(granted = false, versionOutput = "")
            }
        }

        /**
         * Executes commands through `libsu`'s `Shell.cmd(...).exec()`, with automatic fallback
         * to direct `su -c` execution if `libsu`'s cached shell is not root.
         */
        internal fun execRootShell(vararg commands: String): CommandResult {
            ensureShellInitialized()
            if (runCatching { Shell.getCachedShell()?.isRoot }.getOrNull() == false) {
                runCatching { Shell.getCachedShell()?.close() }
            }
            try {
                val shell = runCatching { Shell.getShell() }.getOrNull()
                if (shell != null && shell.isRoot) {
                    val result = Shell.cmd(*commands).exec()
                    val combined = (result.out + result.err).joinToString("\n").trim()
                    return CommandResult(
                        exitCode = result.code,
                        output = combined,
                        isSuccess = result.isSuccess,
                    )
                } else if (shell != null) {
                    runCatching { shell.close() }
                }
            } catch (_: Throwable) {
                // Fall through to direct su -c execution
            }

            // Direct su -c fallback so commands always run as root even if libsu's MainShell failed
            val joinedCommand = commands.joinToString("\n")
            for (suBin in SU_CANDIDATES) {
                try {
                    val process = ProcessBuilder(suBin, "-c", joinedCommand)
                        .redirectErrorStream(true)
                        .start()
                    val finished = process.waitFor(40, TimeUnit.SECONDS)
                    if (!finished) {
                        runCatching { process.destroyForcibly() }
                        return CommandResult(
                            exitCode = -1,
                            output = "ERROR: su command timed out",
                            isSuccess = false,
                        )
                    }
                    val output = runCatching {
                        process.inputStream.bufferedReader().readText().trim()
                    }.getOrDefault("")
                    val code = process.exitValue()
                    return CommandResult(
                        exitCode = code,
                        output = output,
                        isSuccess = code == 0,
                    )
                } catch (_: Throwable) {
                    // Try next candidate
                }
            }
            return CommandResult(
                exitCode = -1,
                output = "ERROR: Unable to execute su",
                isSuccess = false,
            )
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
 * via [RootController.execRootShell] invoking [RuntimeProbe], `am instrument`, `cmd phone`, and `service call`.
 */
private class RootCarrierOverrideService(context: Context) : ICarrierOverrideService {
    private val appContext = context.applicationContext

    override fun asBinder(): IBinder? = null

    override fun destroy() {
        // Managed by RootController.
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
