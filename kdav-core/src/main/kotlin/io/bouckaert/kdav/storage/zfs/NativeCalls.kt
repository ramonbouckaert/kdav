package io.bouckaert.kdav.storage.zfs

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID

/** A function in the C library. */
internal fun nativeFunction(name: String, type: FunctionDescriptor, vararg options: Linker.Option): MethodHandle {
    val linker = Linker.nativeLinker()
    return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), type, *options)
}

/** Questions about files that Java has no way to ask. */
internal object NativeCalls {
    private const val CURRENT_DIRECTORY = -100
    private const val WRITE_AND_SEARCH = 3L
    private const val EFFECTIVE_USER = 0x200L

    /** The same number on every architecture. */
    private const val FACCESSAT2 = 439L

    private const val MAX_HANDLE_SIZE = 128
    private const val HANDLE_HEADER_SIZE = 8L

    /** More than enough for the structure that `statfs` fills in. */
    private const val STATFS_SIZE = 256L

    /** Where `f_fsid` is in that structure on x86-64, ARM64 and RISC-V. */
    private const val DATASET_ID = 56L

    /** An arbitrary value that sets these UUIDs apart from everyone else's. */
    private val fileIds = UUID.fromString("5b0e6d0c-3f0c-4a5c-9a43-6f1d9a3c7f52")

    private val systemCall by lazy {
        nativeFunction(
            "syscall",
            FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG, JAVA_LONG),
            Linker.Option.firstVariadicArg(1),
        )
    }
    private val getHandle by lazy {
        nativeFunction(
            "name_to_handle_at",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT),
        )
    }
    private val getFileSystem by lazy {
        nativeFunction("statfs", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
    }

    /** Whether the user that this thread is acting as can add and remove members of [directory]. */
    fun canChange(directory: Path): Boolean = Arena.ofConfined().use { arena ->
        // The C library's own function might ask about the wrong user.
        val result = systemCall.invoke(
            FACCESSAT2, CURRENT_DIRECTORY.toLong(), arena.path(directory), WRITE_AND_SEARCH, EFFECTIVE_USER,
        ) as Long
        result == 0L
    }

    /**
     * Identifies the file or directory at [path] for all time, or is null if there is nothing there. It is made
     * from ZFS's own ID for the dataset, and the inode's number and generation. When ZFS uses an inode number again,
     * the generation is different.
     */
    fun fileId(path: Path): UUID? = Arena.ofConfined().use { arena ->
        val name = arena.path(path)
        val fileSystem = arena.allocate(STATFS_SIZE, Long.SIZE_BYTES.toLong())
        val handle = arena.allocate(HANDLE_HEADER_SIZE + MAX_HANDLE_SIZE, Long.SIZE_BYTES.toLong())
        handle.set(JAVA_INT, 0, MAX_HANDLE_SIZE)
        val isFound = getFileSystem.invoke(name, fileSystem) as Int == 0 &&
            getHandle.invoke(CURRENT_DIRECTORY, name, handle, arena.allocate(JAVA_INT), 0) as Int == 0
        if (!isFound) return null
        val content = handle.asSlice(HANDLE_HEADER_SIZE, handle.get(JAVA_INT, 0).toLong()).toArray(JAVA_BYTE)
        val dataset = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(fileSystem.get(JAVA_LONG, DATASET_ID)).array()
        uuid(fileIds, dataset + content)
    }

    private fun Arena.path(path: Path): MemorySegment =
        allocateFrom(path.toString(), Charset.forName(System.getProperty("sun.jnu.encoding")))
}

/** The version 5 UUID for [name] in [namespace] (RFC 9562 section 5.5). */
internal fun uuid(namespace: UUID, name: ByteArray): UUID {
    val hash = MessageDigest.getInstance("SHA-1").run {
        update(
            ByteBuffer.allocate(2 * Long.SIZE_BYTES)
                .putLong(namespace.mostSignificantBits)
                .putLong(namespace.leastSignificantBits)
                .array(),
        )
        ByteBuffer.wrap(digest(name))
    }
    val version = hash.getLong() and 0xF000L.inv() or 0x5000L
    val variant = hash.getLong() and (-1L ushr 2) or Long.MIN_VALUE
    return UUID(version, variant)
}
