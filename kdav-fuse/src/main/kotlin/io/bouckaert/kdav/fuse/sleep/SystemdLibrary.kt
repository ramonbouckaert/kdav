package io.bouckaert.kdav.fuse.sleep

import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/**
 * The functions of libsystemd with which programs talk to each other over
 * [D-Bus](https://www.freedesktop.org/software/systemd/man/latest/sd-bus.html). All have been there since version 222.
 * If one fails, that is an [IOException]. A connection may only be used by one thread at a time.
 */
internal class SystemdLibrary private constructor(private val library: SymbolLookup) {
    private val linker = Linker.nativeLinker()
    private val open = function("sd_bus_open_system", ADDRESS)
    private val close = linker.downcallHandle(find("sd_bus_flush_close_unref"), FunctionDescriptor.of(ADDRESS, ADDRESS))
    private val process = function("sd_bus_process", ADDRESS, ADDRESS)
    private val wait = function("sd_bus_wait", ADDRESS, JAVA_LONG)
    private val getProperty = function(
        "sd_bus_get_property_trivial", ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_BYTE, ADDRESS,
    )
    private val forget = linker.downcallHandle(find("sd_bus_message_unref"), FunctionDescriptor.of(ADDRESS, ADDRESS))

    private fun function(name: String, vararg parameters: MemoryLayout): MethodHandle =
        linker.downcallHandle(find(name), FunctionDescriptor.of(JAVA_INT, *parameters))

    private fun find(name: String): MemorySegment = library.find(name).orElseThrow()

    /** Connects to the bus that all programs on this computer share. */
    fun openSystemBus(): MemorySegment = Arena.ofConfined().use {
        val bus = it.allocate(ADDRESS)
        checked(open.invoke(bus) as Int)
        bus.get(ADDRESS, 0)
    }

    fun close(bus: MemorySegment) {
        close.invoke(bus) as MemorySegment
    }

    /** Calls a [method], all of whose [arguments] are strings. The answer has to be forgotten. */
    fun call(bus: MemorySegment, method: Member, vararg arguments: String): MemorySegment = Arena.ofConfined().use {
        // The last parameters of this function can be of any number and type, which it finds out from the one before.
        val fixed = List(CALL_PARAMETERS) { ADDRESS }
        val descriptor = FunctionDescriptor.of(JAVA_INT, *(fixed + arguments.map { ADDRESS }).toTypedArray())
        val call = linker.downcallHandle(
            find("sd_bus_call_method"), descriptor, Linker.Option.firstVariadicArg(CALL_PARAMETERS),
        )
        val answer = it.allocate(ADDRESS)
        val strings = arguments.map(it::allocateFrom)
        val types = it.allocateFrom("s".repeat(arguments.size))
        val all = listOf(bus) + method.names.map(it::allocateFrom) + MemorySegment.NULL + answer + types + strings
        checked(call.invokeWithArguments(all) as Int)
        answer.get(ADDRESS, 0)
    }

    /** Asks for a [property] that is true or false. */
    fun isTrue(bus: MemorySegment, property: Member): Boolean = Arena.ofConfined().use {
        val (service, path, type, name) = property.names.map(it::allocateFrom)
        val value = it.allocate(JAVA_INT)
        val result = getProperty.invoke(bus, service, path, type, name, MemorySegment.NULL, BOOLEAN, value) as Int
        checked(result)
        value.get(JAVA_INT, 0) != 0
    }

    /** Waits until somebody has sent something. */
    fun awaitMessage(bus: MemorySegment) = Arena.ofConfined().use {
        val message = it.allocate(ADDRESS)
        do {
            // Not everything that this does has to do with a message.
            if (checked(process.invoke(bus, message) as Int) == 0) checked(wait.invoke(bus, FOREVER) as Int)
        } while (message.get(ADDRESS, 0) == MemorySegment.NULL)
        forget(message.get(ADDRESS, 0))
    }

    /** Gives the memory of a [message] back, and closes the files that came with it. */
    fun forget(message: MemorySegment) {
        forget.invoke(message) as MemorySegment
    }

    private fun checked(result: Int): Int =
        result.also { if (it < 0) throw IOException("D-Bus has failed: error ${-it}") }

    /** A method or a property that a [service] has at a [path], as part of the interface [type]. */
    class Member(service: String, path: String, type: String, name: String) {
        val names = listOf(service, path, type, name)
    }

    companion object {
        /** Those that are always the same: the connection, four names, two for the answer, and the types. */
        private const val CALL_PARAMETERS = 8
        private const val BOOLEAN = 'b'.code.toByte()
        private const val FOREVER = -1L

        /** Null if this computer does not have it, or if Java may not use it. */
        fun load(name: String = "libsystemd.so.0"): SystemdLibrary? = try {
            SystemdLibrary(SymbolLookup.libraryLookup(name, Arena.global()))
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalCallerException) { // without --enable-native-access, at some time in the future
            null
        } catch (_: NoSuchElementException) { // too old
            null
        }
    }
}
