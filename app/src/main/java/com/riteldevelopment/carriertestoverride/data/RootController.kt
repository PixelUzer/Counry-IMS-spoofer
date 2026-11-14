package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.os.IBinder
import com.riteldevelopment.carriertestoverride.App
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.RuntimeProbe
import com.riteldevelopment.carriertestoverride.withNewRootShell
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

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
 * Root controller copied from `KsuWebUIStandalone`:
 * - Checks root via `Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build().use { it.isRoot }`
 *   submitted on `App.executor`
 * - Executes root commands via `withNewRootShell(true) { newJob().add(...).to(ArrayList(), ArrayList()).exec() }`
 */
class RootController(
    context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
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
     * Exact `checkRoot()` implementation from `KsuWebUIStandalone`:
     * `Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build().use { it.isRoot }`
     */
    suspend fun requestRootAccess(): Boolean = withContext(io) {
        val isRoot = runCatching {
            Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build().use {
                it.isRoot
            }
        }.getOrDefault(false)

        nativeRootGranted = isRoot
        val verOut = if (isRoot) {
            runCatching {
                withNewRootShell(true) {
                    ShellUtils.fastCmd(this, "su -v")
                }.trim()
            }.getOrDefault("")
        } else {
            ""
        }
        if (verOut.isNotEmpty()) {
            cachedSuVersion = verOut
        }
        val managerKind = detectManagerKind(verOut)
        _status.value = if (isRoot) {
            RootStatus.Available(
                manager = managerKind,
                version = verOut.ifEmpty { managerKind.label },
                granted = true,
            )
        } else {
            RootStatus.Denied(managerKind)
        }
        isRoot
    }

    /**
     * Exact `KsuWebUIStandalone` `App.executor.submit` root check with `App.handler.post` callback.
     */
    fun requestRootInteractive(onResult: (Boolean, String) -> Unit) {
        App.executor.submit {
            val isRoot = runCatching {
                Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build().use {
                    it.isRoot
                }
            }.getOrDefault(false)
            nativeRootGranted = isRoot
            val verOut = if (isRoot) {
                runCatching {
                    withNewRootShell(true) {
                        ShellUtils.fastCmd(this, "su -v")
                    }.trim()
                }.getOrDefault("")
            } else {
                ""
            }
            if (verOut.isNotEmpty()) {
                cachedSuVersion = verOut
            }
            val managerKind = detectManagerKind(verOut)
            _status.value = if (isRoot) {
                RootStatus.Available(
                    manager = managerKind,
                    version = verOut.ifEmpty { managerKind.label },
                    granted = true,
                )
            } else {
                RootStatus.Denied(managerKind)
            }
            val message = if (isRoot) {
                "Root (su) активен: isRoot=true · ${managerKind.label} (${verOut.ifEmpty { "uid=0" }})"
            } else {
                "Отказ в доступе Root (isRoot=false). Разрешите доступ для Country IMS settings в Magisk / KernelSU / APatch."
            }
            App.handler.post {
                onResult(isRoot, message)
            }
        }
    }

    fun bindRootService(): ICarrierOverrideService {
        val isRoot = runCatching {
            Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER).build().use {
                it.isRoot
            }
        }.getOrDefault(false)
        nativeRootGranted = isRoot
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

        @JvmStatic
        fun ensureShellInitialized() {
            // Configured in App.onCreate() via Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER))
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
         * Exact `withNewRootShell(true)` execution pattern from `KsuWebUIStandalone`:
         * verifies `this.isRoot` first so commands never silently execute in a non-root shell.
         */
        internal fun execRootShell(vararg commands: String): CommandResult {
            val joinedCommand = commands.joinToString("\n")
            return try {
                withNewRootShell(true) {
                    if (!isRoot) {
                        nativeRootGranted = false
                        return@withNewRootShell CommandResult(
                            exitCode = -1,
                            output = "ERROR: Root access not granted (isRoot=false)",
                            isSuccess = false,
                        )
                    }
                    nativeRootGranted = true
                    val result = newJob().add(joinedCommand).to(ArrayList(), ArrayList()).exec()
                    val stdout = result.out.joinToString("\n")
                    val stderr = result.err.joinToString("\n")
                    val combined = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString("\n").trim()
                    CommandResult(
                        exitCode = result.code,
                        output = combined,
                        isSuccess = result.isSuccess,
                    )
                }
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
 * via [RootController.execRootShell] (`withNewRootShell(true)`).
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
