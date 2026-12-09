package com.riteldevelopment.carriertestoverride

import com.topjohnwu.superuser.Shell

private val rootShellLock = Any()

/**
 * Runs [block] against the persistent `libsu` root shell WITHOUT closing it afterwards.
 * Previously `.use(block)` closed `Shell.getShell()` after every single command, causing
 * every command to spawn a brand-new `su` process and spam Magisk/KernelSU Superuser logs/toasts.
 */
inline fun <T> withNewRootShell(
    globalMnt: Boolean = false,
    block: Shell.() -> T
): T {
    val shell = createRootShell(globalMnt)
    return shell.block()
}

fun createRootShell(globalMnt: Boolean = false): Shell {
    Shell.enableVerboseLogging = BuildConfig.DEBUG
    synchronized(rootShellLock) {
        Shell.getCachedShell()?.let { cached ->
            if (cached.isAlive && cached.isRoot) {
                return cached
            }
            runCatching { cached.close() }
        }
        return Shell.getShell()
    }
}
