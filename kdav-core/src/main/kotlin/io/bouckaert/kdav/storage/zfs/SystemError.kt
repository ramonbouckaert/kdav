package io.bouckaert.kdav.storage.zfs

import java.io.IOException
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.charset.Charset
import java.nio.file.FileSystemException

/**
 * Linux errors that Java has no exception class for. It reports them only as text, in the language of the
 * system, so that text has to come from the system too.
 */
internal enum class SystemError(number: Int, english: String) {
    ArgumentListTooLong(7, "Argument list too long"),
    NoSpaceLeft(28, "No space left on device"),
    NameTooLong(36, "File name too long"),
    QuotaExceeded(122, "Disk quota exceeded"),
    ;

    // Calling native code fails if the application does not allow it.
    private val text: String = runCatching { describe(number) }.getOrDefault(english)

    fun isCauseOf(e: IOException): Boolean = text in ((e as? FileSystemException)?.reason ?: e.message.orEmpty())
}

/** Calls `strerror`. */
private fun describe(error: Int): String {
    val linker = Linker.nativeLinker()
    val function = linker.defaultLookup().find("strerror").orElseThrow()
    val text = linker.downcallHandle(function, FunctionDescriptor.of(ADDRESS, JAVA_INT))
        .invokeWithArguments(error) as MemorySegment
    return text.reinterpret(MAX_LENGTH).getString(0, Charset.forName(System.getProperty("native.encoding")))
}

/** Only a bound: the text ends at its first zero byte. */
private const val MAX_LENGTH = 1024L
