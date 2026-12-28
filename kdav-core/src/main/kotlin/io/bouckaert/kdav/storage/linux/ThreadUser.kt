package io.bouckaert.kdav.storage.linux

import io.bouckaert.kdav.storage.SystemUser
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG

/**
 * Lets one thread access files as another Linux user, the way Samba does. The kernel then checks permissions
 * and sets the owner of new files. Only the user for file access changes, so that the other user cannot send
 * signals to this process. `Files.isWritable` and the like still answer for the user that runs the process, but
 * [NativeCalls.isAllowed] does not.
 */
internal object ThreadUser {
    private const val ROOT = 0
    private const val UNCHANGED = -1

    private val current = ThreadLocal.withInitial { SystemUser.process }

    // Not before they are needed: without other users, kdav also works if the application does not allow native calls.
    private val setUser by lazy { nativeFunction("setfsuid", FunctionDescriptor.of(JAVA_INT, JAVA_INT)) }
    private val setGroup by lazy { nativeFunction("setfsgid", FunctionDescriptor.of(JAVA_INT, JAVA_INT)) }
    private val systemCall by lazy {
        nativeFunction(
            "syscall",
            FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS),
            Linker.Option.firstVariadicArg(1),
        )
    }

    /** The C library's `setgroups` changes every thread, so this calls the kernel directly. */
    private val setGroupsNumber by lazy {
        when (val architecture = System.getProperty("os.arch")) {
            "amd64" -> 116L
            "aarch64", "riscv64" -> 159L
            else -> error("kdav cannot act as other Linux users on $architecture")
        }
    }

    /** Whether this process may act as [user]. */
    fun canBe(user: SystemUser): Boolean = SystemUser.process.id == ROOT || SystemUser.process.id == user.id

    /**
     * Runs [block], which must stay on this thread, as [user]. If that turns out to be impossible, the result is that
     * of [otherwise].
     */
    fun <T> run(
        user: SystemUser,
        otherwise: () -> T = { error("Could not switch to Linux user ${user.id.toUInt()}") },
        block: () -> T,
    ): T {
        val previous = current.get()
        if (user === previous) return block()
        // Another task could continue on the thread that carries a virtual one, and would then be this user too.
        check(!Thread.currentThread().isVirtual) { "Acting as another Linux user needs platform threads" }
        val isPossible = become(user)
        try {
            if (isPossible) return block()
        } finally {
            // Part of it can have worked even if the whole did not. If nothing did, this does not work either.
            check(become(previous) || !isPossible) { "Could not switch back to Linux user ${previous.id.toUInt()}" }
        }
        return otherwise()
    }

    /** Returns whether this worked. */
    private fun become(user: SystemUser): Boolean {
        val groups = Arena.ofConfined().use { arena ->
            val list = arena.allocate(MemoryLayout.sequenceLayout(user.groups.size.toLong(), JAVA_INT))
            user.groups.forEachIndexed { index, group -> list.setAtIndex(JAVA_INT, index.toLong(), group.id) }
            systemCall.invoke(setGroupsNumber, user.groups.size.toLong(), list) as Long
        }
        setGroup.invoke(user.group)
        setUser.invoke(user.id)
        // These two report no errors. They return the previous value, even if the new one is not valid.
        val isDone = groups == 0L && setGroup.invoke(UNCHANGED) as Int == user.group &&
            setUser.invoke(UNCHANGED) as Int == user.id
        if (isDone) current.set(user)
        return isDone
    }
}
