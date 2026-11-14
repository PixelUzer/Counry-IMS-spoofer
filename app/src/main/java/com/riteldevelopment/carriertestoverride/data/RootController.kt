package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.os.IBinder
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Which privileged execution backend the user prefers.
 *
 * - [AUTO]: Prefers direct Root Manager (`Magisk` / `KernelSU` / `APatch`) when available, falling back to `Shizuku`.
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
 * Direct Root Manager controller (Magisk, KernelSU, APatch) that executes privileged telephony and
 * CarrierConfig operations as `uid=0` via `su` + `app_process`, completely bypassing Shizuku.
 */
class RootController(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
    private val _status = MutableStateFlow<RootStatus>(RootStatus.NotAvailable)
    val status: StateFlow<RootStatus> = _status.asStateFlow()

    fun refreshStatus() {
        val suBinary = findSuBinary()
        if (suBinary == null && !isManagerInstalled(RootManagerKind.MAGISK) &&
            !isManagerInstalled(RootManagerKind.KERNEL_SU) &&
            !isManagerInstalled(RootManagerKind.APATCH)
        ) {
            _status.value = RootStatus.NotAvailable
            return
        }

        val versionOut = runCommand(3, suBinary ?: "su", "-v")
        val managerKind = detectManagerKind(versionOut.output)
        val idCheck = runCommand(5, suBinary ?: "su", "-c", "id")
        val granted = idCheck.exitCode == 0 && idCheck.output.contains("uid=0")
        _status.value = RootStatus.Available(
            manager = managerKind,
            version = versionOut.output.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { managerKind.label },
            granted = granted,
        )
    }

    suspend fun requestRootAccess(): Boolean = withContext(io) {
        val suBinary = findSuBinary() ?: "su"
        val versionOut = runCommand(4, suBinary, "-v")
        val managerKind = detectManagerKind(versionOut.output)
        val result = runCommand(15, suBinary, "-c", "id")
        val granted = result.exitCode == 0 && result.output.contains("uid=0")
        _status.value = if (granted) {
            RootStatus.Available(
                manager = managerKind,
                version = versionOut.output.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { managerKind.label },
                granted = true,
            )
        } else {
            RootStatus.Denied(managerKind)
        }
        granted
    }

    fun bindRootService(): ICarrierOverrideService {
        val current = _status.value
        if (current !is RootStatus.Available || !current.granted) {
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

        internal fun runCommand(timeoutSeconds: Long, vararg command: String): CommandResult {
            var process: Process? = null
            return try {
                process = ProcessBuilder(*command).redirectErrorStream(true).start()
                val output = StringBuilder()
                val reader = Thread {
                    runCatching {
                        process.inputStream.bufferedReader().useLines { lines ->
                            lines.forEach { line ->
                                if (output.length < 16_384) {
                                    if (output.isNotEmpty()) output.append('\n')
                                    output.append(line)
                                }
                            }
                        }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    return CommandResult(-1, output.toString(), timedOut = true)
                }
                reader.join(1000)
                CommandResult(process.exitValue(), output.toString(), timedOut = false)
            } catch (t: Throwable) {
                CommandResult(-1, "${t.javaClass.simpleName}: ${t.message.orEmpty()}", timedOut = false)
            } finally {
                process?.destroy()
            }
        }
    }

    internal data class CommandResult(
        val exitCode: Int,
        val output: String,
        val timedOut: Boolean,
    )
}

/**
 * Implementation of [ICarrierOverrideService] that runs every operation directly under Root (`su`)
 * via `app_process` invoking [RuntimeProbe], bypassing Shizuku completely.
 */
private class RootCarrierOverrideService(context: Context) : ICarrierOverrideService {
    private val appContext = context.applicationContext

    override fun asBinder(): IBinder? = null

    override fun destroy() {
        // Stateless per-command root invocation; nothing to tear down.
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
        val su = RootController.findSuBinary() ?: "su"
        val escapedArgs = probeArgs.joinToString(" ") { shellEscape(it) }
        val cmd = "CLASSPATH=${shellEscape(apkPath)} /system/bin/app_process / " +
            "${RuntimeProbe::class.java.name} $escapedArgs"
        val res = RootController.runCommand(35, su, "-c", cmd)
        if (res.timedOut) {
            return "ERROR: Root execution timed out after 35s"
        }
        return res.output.trim()
    }

    private fun argOrDash(value: String?): String =
        if (value.isNullOrBlank()) "-" else value

    private fun shellEscape(arg: String): String =
        "'" + arg.replace("'", "'\\''") + "'"
}
