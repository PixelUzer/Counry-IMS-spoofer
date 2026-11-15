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
    val builder = Shell.Builder.create().setTimeout(30)
    if (globalMnt) {
        builder.setFlags(Shell.FLAG_MOUNT_MASTER)
    }
    val shell = builder.build()
    if (!shell.isRoot && globalMnt) {
        runCatching { shell.close() }
        return Shell.Builder.create().setTimeout(30).build()
    }
    return shell
}
