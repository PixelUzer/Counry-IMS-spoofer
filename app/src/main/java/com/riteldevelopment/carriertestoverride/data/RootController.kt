package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.os.IBinder
import com.riteldevelopment.carriertestoverride.App
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import com.riteldevelopment.carriertestoverride.createRootShell
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Which privileged execution backend the user prefers.
 *
 * - [AUTO]: Prefers direct Root Manager (`Magisk` / `KernelSU` / `APatch`) when available or when Shizuku is not running.
 * - [ROOT]: Uses Root (`su`) exclusively, completely bypassing Shizuku.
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
 * Root controller supporting `KsuWebUIStandalone` (`libsu` `withNewRootShell(true)`)
 * as well as Magisk Alpha 31100 (`/debug_ramdisk/su` & interactive stdin `su`).
 */
class RootController(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
    private val _status = MutableStateFlow<RootStatus>(RootStatus.NotAvailable)
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    /**
     * Passive status update that preserves an already-granted Root state.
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
        if (_status.value is RootStatus.NotAvailable) {
            _status.value = RootStatus.Available(
                manager = managerKind,
                version = managerKind.label,
                granted = false,
            )
        }
    }

    fun applyNativeRootResult(granted: Boolean) {
        if (granted) {
            nativeRootGranted = true
        }
        val managerKind = detectManagerKind(cachedSuVersion)
        _status.value = if (nativeRootGranted) {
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
     * Probes and requests Root access using `KsuWebUIStandalone`'s `createRootShell(true)`
     * plus Magisk Alpha 31100 fallback (`/debug_ramdisk/su` / interactive stdin `su`).
     */
    suspend fun requestRootAccess(): Boolean = withContext(io) {
        val isRoot = probeRootShellBlocking()
        val managerKind = detectManagerKind(cachedSuVersion)
        _status.value = if (isRoot) {
            RootStatus.Available(
                manager = managerKind,
                version = cachedSuVersion.ifEmpty { managerKind.label },
                granted = true,
            )
        } else {
            RootStatus.Denied(managerKind)
        }
        isRoot
    }

    /**
     * Requests Root interactively using `libsu`'s `Shell.getShell { shell -> ... }` (after clearing
     * any cached non-root shell so Magisk displays the Superuser grant dialog).
     */
    fun requestRootInteractive(onResult: (Boolean, String) -> Unit) {
        App.executor.execute {
            val isRoot = probeRootShellBlocking()
            val managerKind = detectManagerKind(cachedSuVersion)
            _status.value = if (isRoot) {
                RootStatus.Available(
                    manager = managerKind,
                    version = cachedSuVersion.ifEmpty { managerKind.label },
                    granted = true,
                )
            } else {
                RootStatus.Denied(managerKind)
            }
            val message = if (isRoot) {
                "Root (su) активен: isRoot=true · ${managerKind.label} (${cachedSuVersion.ifEmpty { "uid=0" }})"
            } else {
                "Root (su) не получен (isRoot=false). Проверьте всплывающее уведомление/окно Magisk или откройте Magisk → Superuser."
            }
            App.handler.post {
                onResult(isRoot, message)
            }
        }
    }

    fun bindRootService(): ICarrierOverrideService {
        val isRoot = if (nativeRootGranted) true else probeRootShellBlocking()
        if (!isRoot) {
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

        @Volatile
        private var resolvedSuBinary: String = "su"

        internal val checkInFlight = AtomicBoolean(false)

        @JvmStatic
        fun ensureShellInitialized() {
            // Configured in App.onCreate()
        }

        private val SU_CANDIDATES = listOf(
            "su",
            "/debug_ramdisk/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        )

        fun findSuBinary(): String? = SU_CANDIDATES.firstOrNull { path ->
            path != "su" && runCatching { File(path).exists() }.getOrDefault(false)
        }

        /**
         * Requests and verifies Root using `libsu`'s `Shell.getShell()` (plain `su`, no `--mount-master`):
         * - Clears any cached non-root shell first so `Shell.getShell()` always spawns a real `su`
         *   process if Root was not yet granted.
         * - Spawns ONLY ONE `su` process and keeps `stdin` open (unlike `exit\n` which closes the shell)
         *   while Magisk Alpha displays the interactive Superuser popup dialog.
         */
        internal fun probeRootShellBlocking(): Boolean {
            val libsuGranted = runCatching {
                Shell.getCachedShell()?.let { cached ->
                    if (cached.isAlive && cached.isRoot) {
                        nativeRootGranted = true
                        runCatching { OverrideStore(App.instance).setRootGrantedOnce(true) }
                        return true
                    }
                    runCatching { cached.close() }
                }
                val shell = Shell.getShell()
                val ok = shell.isAlive && shell.isRoot
                if (ok) {
                    val ver = runCatching { ShellUtils.fastCmd(shell, "su -v").trim() }.getOrDefault("")
                    if (ver.isNotEmpty()) {
                        cachedSuVersion = ver
                    }
                } else {
                    runCatching { shell.close() }
                }
                ok
            }.getOrDefault(false)

            if (libsuGranted) {
                nativeRootGranted = true
                runCatching { OverrideStore(App.instance).setRootGrantedOnce(true) }
                return true
            }

            nativeRootGranted = false
            return false
        }

        /**
         * Executes commands under the persistent cached `libsu` Root shell (`Shell.getShell()`)
         * so Magisk / KernelSU / APatch only authorizes ONE persistent `su` session per process
         * lifetime instead of spawning a new `su` binary for every individual command.
         * Falls back to direct `su` only if `libsu` fails to establish a root shell.
         */
        internal fun execRootShell(vararg commands: String): CommandResult {
            val joinedCommand = commands.joinToString("\n")
            // 1. Reuse persistent libsu root shell (does NOT close Shell.getShell() after exec)
            val libsuResult = runCatching {
                val shell = createRootShell(true)
                if (!shell.isAlive || !shell.isRoot) {
                    null
                } else {
                    nativeRootGranted = true
                    val result = shell.newJob().add(joinedCommand).to(ArrayList(), ArrayList()).exec()
                    val stdout = result.out.joinToString("\n")
                    val stderr = result.err.joinToString("\n")
                    val combined = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString("\n").trim()
                    CommandResult(
                        exitCode = result.code,
                        output = combined,
                        isSuccess = result.isSuccess,
                    )
                }
            }.getOrNull()

            if (libsuResult != null) {
                return libsuResult
            }

            // 2. Fallback to direct interactive su (e.g. /debug_ramdisk/su on Magisk Alpha 31100)
            return try {
                val pb = ProcessBuilder(resolvedSuBinary)
                val env = pb.environment()
                val currentPath = env["PATH"].orEmpty()
                if (!currentPath.contains("/debug_ramdisk")) {
                    env["PATH"] = "/debug_ramdisk:/system/bin:/system/xbin:/sbin:$currentPath"
                }
                pb.redirectErrorStream(true)
                val process = pb.start()
                process.outputStream.bufferedWriter().use { writer ->
                    writer.write("id\n")
                    writer.write(joinedCommand)
                    writer.write("\nexit\n")
                    writer.flush()
                }
                val rawOutput = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val finished = process.waitFor(30, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    return CommandResult(
                        exitCode = -1,
                        output = "ERROR: Root su timed out",
                        isSuccess = false,
                    )
                }
                if (!rawOutput.contains("uid=0")) {
                    nativeRootGranted = false
                    return CommandResult(
                        exitCode = -1,
                        output = "ERROR: Root access not granted (isRoot=false)",
                        isSuccess = false,
                    )
                }
                nativeRootGranted = true
                val cleanedOutput = rawOutput
                    .lineSequence()
                    .filterNot { it.startsWith("uid=0(") }
                    .joinToString("\n")
                    .trim()
                val exitCode = process.exitValue()
                CommandResult(
                    exitCode = exitCode,
                    output = cleanedOutput,
                    isSuccess = exitCode == 0,
                )
            } catch (e: Throwable) {
                CommandResult(
                    exitCode = -1,
                    output = "ERROR: ${e.javaClass.simpleName}: ${e.message.orEmpty()}",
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
 * via [RootController.execRootShell].
 */
private class RootCarrierOverrideService(context: Context) : ICarrierOverrideService {
    private val appContext = context.applicationContext
    private val store = OverrideStore(appContext)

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
    ): String {
        val inflateSignal = store.inflateSignalStrength()
        val forceLtePlus = store.forceLtePlusAggregation()
        val honestNetSignal = store.honestNetworkAndSignal()
        return execProbe(
            "apply-full",
            subId.toString(),
            argOrDash(mccMnc),
            argOrDash(imsi),
            argOrDash(carrierName),
            argOrDash(countryIso),
            overrideSimIdentity.toString(),
            overrideAppCountry.toString(),
            overrideCarrierName.toString(),
            inflateSignal.toString(),
            forceLtePlus.toString(),
            honestNetSignal.toString(),
        )
    }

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
    ): String {
        val inflateSignal = store.inflateSignalStrength()
        val forceLtePlus = store.forceLtePlusAggregation()
        val honestNetSignal = store.honestNetworkAndSignal()
        return execProbe(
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
            inflateSignal.toString(),
            forceLtePlus.toString(),
            honestNetSignal.toString(),
        )
    }

    override fun clearAllCarrierConfigOverrides(subId: Int): String =
        execProbe("country-clear-all", subId.toString())

    override fun refreshTargetApps(packages: Array<out String>?, wipeMode: Int, relaunch: Boolean): String {
        val joined = packages?.joinToString(",")?.ifEmpty { "-" } ?: "-"
        return execProbe("refresh-apps", joined, wipeMode.toString(), relaunch.toString())
    }

    override fun applyAospCarrierTweaks(
        subId: Int,
        countryIso: String?,
        carrierName: String?,
        overrideCarrierName: Boolean,
        inflateSignalStrength: Boolean,
        forceLtePlusAggregation: Boolean,
        honestNetworkAndSignal: Boolean,
    ): String = execProbe(
        "aosp-tweaks",
        subId.toString(),
        argOrDash(countryIso),
        argOrDash(carrierName),
        overrideCarrierName.toString(),
        inflateSignalStrength.toString(),
        forceLtePlusAggregation.toString(),
        honestNetworkAndSignal.toString(),
    )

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

    override fun syncCarrierTweaks(
        inflateSignalStrength: Boolean,
        forceLtePlusAggregation: Boolean,
        honestNetworkAndSignal: Boolean,
    ) {
        com.riteldevelopment.carriertestoverride.CarrierConfigBridge.setAospTweaksState(
            inflateSignalStrength,
            forceLtePlusAggregation,
            honestNetworkAndSignal,
        )
    }

    override fun applySimIdentityFast(
        subId: Int,
        mccMnc: String?,
        imsi: String?,
        carrierName: String?,
    ): String = execProbe(
        "sim-fast",
        subId.toString(),
        argOrDash(mccMnc),
        argOrDash(imsi),
        argOrDash(carrierName),
    )

    override fun applyPixelImsFlags(
        subIdsCsv: String?,
        flagsSpec: String?,
    ): String = execProbe(
        "ims-apply",
        argOrDash(subIdsCsv),
        argOrDash(flagsSpec),
    )

    override fun setAirplaneModeShell(enabled: Boolean): String {
        val flag = if (enabled) "1" else "0"
        val mode = if (enabled) "enable" else "disable"
        val boolStr = if (enabled) "true" else "false"
        val cmd = "settings put global airplane_mode_on $flag; " +
            "cmd connectivity airplane-mode $mode 2>/dev/null || " +
            "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $boolStr >/dev/null 2>&1"
        val res = RootController.execRootShell(cmd)
        return if (res.isSuccess) "OK:airplane_mode=$enabled" else "WARN:airplane_mode=$enabled (${res.output})"
    }

    override fun scrubGoogleServicesSimCache(countryIso: String?): String {
        val iso = countryIso?.trim()?.lowercase().orEmpty()
        val sb = StringBuilder()
        if (iso.length == 2 && iso.all { it in 'a'..'z' }) {
            sb.append("setprop gsm.sim.operator.iso-country ").append(iso).append(',').append(iso).append("; ")
            sb.append("setprop gsm.operator.iso-country ").append(iso).append(',').append(iso).append("; ")
        }
        sb.append(
            "for pkg in com.google.android.gms com.android.vending com.google.android.gsf " +
                "com.google.android.apps.safetyhub com.google.android.dialer com.google.android.apps.messaging; do " +
                "am force-stop \"\$pkg\" >/dev/null 2>&1; " +
                "done"
        )
        val res = RootController.execRootShell(sb.toString())
        return if (res.isSuccess) "OK:gms_scrubbed($iso)" else "WARN:gms_scrub(${res.output})"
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
