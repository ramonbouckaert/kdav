package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.linux.ThreadUser
import java.io.File
import java.io.IOException

/** Many systems leave the directory that it is in out of the `PATH` of ordinary users. */
private val command: String by lazy {
    (System.getenv("PATH").orEmpty().split(':') + listOf("/usr/local/sbin", "/usr/sbin", "/sbin"))
        .map { File(it, "zfs") }.firstOrNull { it.canExecute() }?.path ?: "zfs"
}

/** Runs `zfs` as this process, for whoever the current thread is acting, and returns what it prints. */
internal fun zfs(vararg arguments: String): String = ThreadUser.run(SystemUser.process) {
    val builder = ProcessBuilder(command, *arguments).redirectErrorStream(true)
    builder.environment()["LC_ALL"] = "C"
    val process = builder.start()
    process.outputStream.close()
    val output = process.inputReader().use { it.readText() }
    if (process.waitFor() != 0) throw IOException(output.lines().filter { it.isNotBlank() }.joinToString(" "))
    output
}
