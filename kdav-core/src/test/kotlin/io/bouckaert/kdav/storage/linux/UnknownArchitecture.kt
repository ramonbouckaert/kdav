package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.SystemUser

/**
 * Acts as this process and then as another user, on a kind of processor that kdav does not know. [ThreadUserTest] runs
 * this in a process of its own, because a process looks for the kind only once.
 */
fun main() {
    System.setProperty("os.arch", "unknown")
    println(ThreadUser.run(SystemUser.process) { "It works" })
    val daemon = SystemUser(1, "daemon", 1, emptyList())
    println(runCatching { ThreadUser.run(daemon) { } }.exceptionOrNull()?.message)
}
