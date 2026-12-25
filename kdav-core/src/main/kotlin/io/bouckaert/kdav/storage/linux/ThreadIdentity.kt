package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.Identity

/** Acts for a Linux [user]. That is null if it is the one that runs this process, which needs nothing to be changed. */
internal class ThreadIdentity(private val user: SystemUser?) : Identity {
    override fun <T> asUser(block: () -> T): T = if (user == null) block() else ThreadUser.run(user, block = block)

    override fun <T> asServer(block: () -> T): T =
        if (user == null) block() else ThreadUser.run(SystemUser.process, block = block)

    override fun <T> asOwnerOf(entry: Entry, block: () -> T): T {
        if (Thread.currentThread().isVirtual) return asServer(block) // it cannot act as anybody else
        // What owners may do does not depend on the groups that they are in.
        val owner = SystemUser(entry.owner, entry.owner.toUInt().toString(), entry.group, groups = emptyList())
        return ThreadUser.run(owner, otherwise = { asServer(block) }, block)
    }
}
