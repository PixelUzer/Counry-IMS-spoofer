package com.riteldevelopment.carriertestoverride

import com.topjohnwu.superuser.Shell

inline fun <T> withNewRootShell(
    globalMnt: Boolean = false,
    block: Shell.() -> T
): T {
    return createRootShell(globalMnt).use(block)
}

fun createRootShell(globalMnt: Boolean = false): Shell {
    Shell.enableVerboseLogging = BuildConfig.DEBUG
    Shell.getCachedShell()?.let { cached ->
        if (!cached.isRoot) {
            runCatching { cached.close() }
        }
    }
    return Shell.getShell()
}
