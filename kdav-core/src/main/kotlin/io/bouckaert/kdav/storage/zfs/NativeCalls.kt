package io.bouckaert.kdav.storage.zfs

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID

/** A function in the C library. */
internal fun nativeFunction(name: String, type: FunctionDescriptor, vararg options: Linker.Option): MethodHandle {
    val linker = Linker.nativeLinker()
    return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), type, *options)
}

/** What Java has no way to do with files. */
internal object NativeCalls {
    private const val CURRENT_DIRECTORY = -100
    private const val EFFECTIVE_USER = 0x200L

    /** The same number on every architecture. */
    private const val FACCESSAT2 = 439L

    private const val MAX_HANDLE_SIZE = 128
    private const val HANDLE_HEADER_SIZE = 8L

    /** More than enough for the structure that `statfs` fills in. */
    private const val STATFS_SIZE = 256L

    /** Where `f_fsid` is in that structure on x86-64, ARM64 and RISC-V. */
    private const val DATASET_ID = 56L

    /** Enough for nearly every ACL, and the most that Linux allows. */
    private val attributeSizes = listOf(4096L, 65536L)

    private const val NOT_PERMITTED = 1
    private const val NOT_FOUND = 2
    private const val ACCESS_DENIED = 13
    private const val TOO_BIG_FOR_BUFFER = 34
    private const val NO_ATTRIBUTE = 61
    private const val NOT_SUPPORTED = 95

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

    /** Where functions with this option leave the number of the error that they had. */
    private val errorState = Linker.Option.captureStateLayout()
    private val errorOffset = errorState.byteOffset(MemoryLayout.PathElement.groupElement("errno"))
    private val getAttribute by lazy {
        nativeFunction(
            "lgetxattr",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG),
            Linker.Option.captureCallState("errno"),
        )
    }
    private val setAttribute by lazy {
        nativeFunction(
            "lsetxattr",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT),
            Linker.Option.captureCallState("errno"),
        )
    }
    private val removeAttribute by lazy {
        nativeFunction(
            "lremovexattr",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
            Linker.Option.captureCallState("errno"),
        )
    }

    /** Whether the user that this thread is acting as has the permission [bits] (read 4, write 2, execute 1). */
    fun isAllowed(path: Path, bits: Int): Boolean = Arena.ofConfined().use { arena ->
        // The C library's own function might ask about the wrong user.
        val result = systemCall.invoke(
            FACCESSAT2, CURRENT_DIRECTORY.toLong(), arena.path(path), bits.toLong(), EFFECTIVE_USER,
        ) as Long
        result == 0L
    }

    /** The extended attribute [name], including its namespace. Null if there is none, or there cannot be. */
    fun attribute(path: Path, name: String): ByteArray? = Arena.ofConfined().use { arena ->
        val state = arena.allocate(errorState)
        for (capacity in attributeSizes) {
            val value = arena.allocate(capacity)
            val size = getAttribute.invoke(state, arena.path(path), arena.allocateFrom(name), value, capacity) as Long
            if (size >= 0) return value.asSlice(0, size).toArray(JAVA_BYTE)
            when (val error = state.get(JAVA_INT, errorOffset)) {
                NO_ATTRIBUTE, NOT_SUPPORTED -> return null
                TOO_BIG_FOR_BUFFER -> continue
                else -> throw exception(path, error)
            }
        }
        throw exception(path, TOO_BIG_FOR_BUFFER)
    }

    /**
     * Replaces the extended attribute [name], or removes it if [value] is null. Unlike Java, this does not need
     * permission to read the file. Returns false if the file system does not support the attribute.
     */
    fun replaceAttribute(path: Path, name: String, value: ByteArray?): Boolean = Arena.ofConfined().use { arena ->
        val state = arena.allocate(errorState)
        val result = if (value == null) {
            removeAttribute.invoke(state, arena.path(path), arena.allocateFrom(name)) as Int
        } else {
            val content = arena.allocateFrom(JAVA_BYTE, *value)
            val size = value.size.toLong()
            setAttribute.invoke(state, arena.path(path), arena.allocateFrom(name), content, size, 0) as Int
        }
        val error = if (result == 0) 0 else state.get(JAVA_INT, errorOffset)
        when {
            error == 0 || value == null && error == NO_ATTRIBUTE -> true
            error == NOT_SUPPORTED -> false
            else -> throw exception(path, error)
        }
    }

    /** What Java would throw for this [error]. */
    private fun exception(path: Path, error: Int): FileSystemException = when (error) {
        NOT_FOUND -> NoSuchFileException(path.toString())
        ACCESS_DENIED, NOT_PERMITTED -> AccessDeniedException(path.toString())
        else -> FileSystemException(path.toString(), null, describe(error))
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
