package io.bouckaert.kdav.fuse.mount

import org.cryptomator.jfuse.api.FileInfo
import org.cryptomator.jfuse.api.Fuse
import org.cryptomator.jfuse.api.Stat
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.reflect.Field
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import kotlin.io.path.readLines

// What jFUSE does not offer, but has somewhere inside. These offsets are the same on all 64-bit Linux systems.

private const val FILE_INFO_BITS = 4L
private const val WRITE_PAGE = 1
private const val DIRECT_IO = 2
private const val KEEP_CACHE = 4
private const val STAT_BLOCKS = 64L
private const val CONTEXT_THREAD = 16L

/** In bytes, whatever the file system uses. */
private const val STAT_BLOCK = 512

/**
 * Whether the kernel writes this by itself, because a program has changed the file in its memory. Another program can
 * have opened the file then, so its flags mean nothing.
 */
internal val FileInfo.isWritePage: Boolean get() = memory(this).get(JAVA_INT, FILE_INFO_BITS) and WRITE_PAGE != 0

/** Tells the kernel what it may do with the content of a file that is being opened. */
internal fun FileInfo.setCaching(isDirect: Boolean, keepsCache: Boolean) {
    val bits = (if (isDirect) DIRECT_IO else 0) or (if (keepsCache) KEEP_CACHE else 0)
    val memory = memory(this)
    memory.set(JAVA_INT, FILE_INFO_BITS, memory.get(JAVA_INT, FILE_INFO_BITS) or bits)
}

/** Sets how much room a file takes. Without this, `du` would show nothing, and some programs would see only holes. */
internal fun Stat.setRoom(size: Long) = memory(this).set(JAVA_LONG, STAT_BLOCKS, (size + STAT_BLOCK - 1) / STAT_BLOCK)

/** Waits until this is not mounted anymore, for whatever reason. */
internal fun Fuse.awaitEnd() {
    // This runs one thing after the other, and the first is what answers the kernel.
    val executor = loop.get(this) as ExecutorService
    executor.submit { }.get()
}

private val loop: Field = field(Fuse::class.java, "executor")

private val memoryFields = object : ClassValue<Field>() {
    override fun computeValue(type: Class<*>) = field(type, "segment")
}

private fun memory(wrapper: Any) = memoryFields.get(wrapper.javaClass).get(wrapper) as MemorySegment

private fun field(type: Class<*>, name: String): Field = type.getDeclaredField(name).apply { isAccessible = true }

/**
 * Where libfuse is. jFUSE needs a full path, or else a name that only the packages for developers have. This lets Linux
 * look for it, which knows all the right places, and then sees what that has loaded.
 */
internal fun findLibfuse(names: List<String> = listOf("libfuse3.so.4", "libfuse3.so.3")): String? {
    if (names.none(::load)) return null
    val files = Path.of("/proc/self/maps").readLines().map { "/" + it.substringAfter('/', "") }
    return files.first { it.substringAfterLast('/').startsWith("libfuse3.so") }
}

/**
 * Returns what says for which thread the kernel is asking, while we answer that. It is 0 if that is in a container of
 * which we know nothing.
 */
internal fun findCaller(libfuse: String): () -> Int {
    val function = SymbolLookup.libraryLookup(Path.of(libfuse), Arena.global()).find("fuse_get_context").orElseThrow()
    val context = Linker.nativeLinker().downcallHandle(function, FunctionDescriptor.of(ADDRESS))
    return {
        val memory = context.invoke() as MemorySegment
        memory.reinterpret(CONTEXT_THREAD + JAVA_INT.byteSize()).get(JAVA_INT, CONTEXT_THREAD)
    }
}

private fun load(library: String): Boolean = try {
    SymbolLookup.libraryLookup(library, Arena.global())
    true
} catch (_: IllegalArgumentException) {
    false
}
