package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.SystemUser
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.Path

/**
 * Lets one thread access files as another Linux user, the way Samba does. The kernel then checks permissions
 * and sets the owner of new files. Only the user for file access changes, so that the other user cannot send
 * signals to this process. `Files.isWritable` and the like still answer for the user that runs the process.
 */
internal object ThreadUser {
    private const val ROOT = 0
    private const val UNCHANGED = -1

    /** The user that runs this process. */
    val process: SystemUser = Files.readAllLines(Path.of("/proc/thread-self/status")).let { status ->
        fun ids(field: String) = status.first { it.startsWith("$field:") }.substringAfter(':').trim()
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toUInt().toInt() }
        SystemUser(ids("Uid").last(), ids("Gid").last(), ids("Groups"))
    }

    private val current = ThreadLocal.withInitial { process }

    private val setUser = function("setfsuid", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private val setGroup = function("setfsgid", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private val systemCall = function(
        "syscall",
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS),
        Linker.Option.firstVariadicArg(1),
    )

    /** The C library's `setgroups` changes every thread, so this calls the kernel directly. */
    private val setGroupsNumber = when (val architecture = System.getProperty("os.arch")) {
        "amd64" -> 116L
        "aarch64" -> 159L
        else -> error("kdav cannot act as other Linux users on $architecture")
    }

    /** Whether this process may act as [user]. */
    fun canBe(user: SystemUser): Boolean = process.id == ROOT || process.id == user.id

    /** Runs [block], which must stay on this thread, as [user]. */
    fun <T> run(user: SystemUser, block: () -> T): T {
        val previous = current.get()
        if (user === previous) return block()
        // Another task could continue on the thread that carries a virtual one, and would then be this user too.
        check(!Thread.currentThread().isVirtual) { "Acting as another Linux user needs platform threads" }
        try {
            become(user)
            return block()
        } finally {
            become(previous)
        }
    }

    private fun become(user: SystemUser) {
        val groups = Arena.ofConfined().use { arena ->
            val list = arena.allocate(MemoryLayout.sequenceLayout(user.groups.size.toLong(), JAVA_INT))
            user.groups.forEachIndexed { index, group -> list.setAtIndex(JAVA_INT, index.toLong(), group) }
            systemCall.invoke(setGroupsNumber, user.groups.size.toLong(), list) as Long
        }
        setGroup.invoke(user.group)
        setUser.invoke(user.id)
        // These two report no errors. They return the previous value, even if the new one is not valid.
        val isDone = groups == 0L && setGroup.invoke(UNCHANGED) as Int == user.group &&
            setUser.invoke(UNCHANGED) as Int == user.id
        check(isDone) { "Could not switch to Linux user ${user.id.toUInt()}" }
        current.set(user)
    }

    private fun function(name: String, type: FunctionDescriptor, vararg options: Linker.Option): MethodHandle {
        val linker = Linker.nativeLinker()
        return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), type, *options)
    }
}
