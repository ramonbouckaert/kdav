package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.filesystem.Identity

/** Acts for a Linux [user]. That is null if it is the one that runs this process, which needs nothing to be changed. */
internal class ThreadIdentity(private val user: SystemUser?) : Identity {
    override fun <T> asUser(block: () -> T): T = if (user == null) block() else ThreadUser.run(user, block)

    override fun <T> asServer(block: () -> T): T =
        if (user == null) block() else ThreadUser.run(SystemUser.process, block)
}
