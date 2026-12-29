package io.bouckaert.kdav.fuse.sleep

import java.io.FileInputStream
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
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Takes the place of logind, on a bus of its own in the [directory]. Programs find it there if their environment has
 * its [address] as `DBUS_SYSTEM_BUS_ADDRESS`. It never puts the computer to sleep.
 */
internal class FakeLogind(directory: Path) : AutoCloseable {
    val address = "unix:path=${directory.resolve("bus")}"

    /** What programs have said about each delay that they still have. */
    val delays = CopyOnWriteArrayList<List<String>>()

    private val daemon = ProcessBuilder(
        "dbus-daemon", "--session", "--nofork", "--nopidfile", "--print-address", "--address=$address",
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()

    private val arena = Arena.ofShared()
    private val linker = Linker.nativeLinker()
    private val systemd = SymbolLookup.libraryLookup("libsystemd.so.0", arena)

    // A connection may only be used by one thread, which does all of this.
    private val tasks = ConcurrentLinkedQueue<() -> Unit>()
    private var isGoingToSleep = false

    @Volatile
    private var isClosed = false
    private val bus: MemorySegment
    private val loop: Thread

    init {
        check(daemon.inputReader().readLine() != null) { "dbus-daemon does not start" }
        val pointer = arena.allocate(ADDRESS)
        call("sd_bus_new", pointer)
        bus = pointer.get(ADDRESS, 0)
        call("sd_bus_set_address", bus, text(address))
        call("sd_bus_set_bus_client", bus, 1)
        call("sd_bus_start", bus)
        call("sd_bus_request_name", bus, text("org.freedesktop.login1"), 0L)
        loop = thread(name = "logind") {
            while (!isClosed) {
                tasks.poll()?.invoke()
                val isIdle = call("sd_bus_process", bus, pointer) == 0
                pointer.get(ADDRESS, 0).takeIf { it != MemorySegment.NULL }?.let(::answer)
                if (isIdle) call("sd_bus_wait", bus, 10_000L) // in microseconds
            }
        }
    }

    fun goToSleep() = say(true)

    fun wakeUp() = say(false)

    private fun say(isStart: Boolean) {
        tasks += {
            isGoingToSleep = isStart
            val names = listOf("/org/freedesktop/login1", MANAGER, "PrepareForSleep", "b").map(::text)
            call("sd_bus_emit_signal", bus, *names.toTypedArray(), if (isStart) 1 else 0, fixed = 5)
        }
    }

    private fun answer(message: MemorySegment) {
        when {
            isCall(message, MANAGER, "Inhibit") -> delay(message)
            isCall(message, "org.freedesktop.DBus.Properties", "Get") -> {
                val value = if (isGoingToSleep) 1 else 0
                call("sd_bus_reply_method_return", message, text("v"), text("b"), value, fixed = 2)
            }
        }
    }

    private fun isCall(message: MemorySegment, type: String, name: String) =
        call("sd_bus_message_is_method_call", message, text(type), text(name)) > 0

    private fun delay(message: MemorySegment) {
        if (isGoingToSleep) {
            call("sd_bus_reply_method_errno", message, EINPROGRESS, MemorySegment.NULL)
            return
        }
        val delay = List(4) {
            val string = arena.allocate(ADDRESS)
            call("sd_bus_message_read_basic", message, 's'.code.toByte(), string)
            string.get(ADDRESS, 0).reinterpret(Long.MAX_VALUE).getString(0)
        }
        val pipe = arena.allocate(JAVA_INT, 2)
        call("pipe", pipe)
        val (reader, writer) = List(2) { pipe.getAtIndex(JAVA_INT, it.toLong()) }
        delays += delay
        call("sd_bus_reply_method_return", message, text("h"), writer, fixed = 2) // this copies it
        call("close", writer)
        // It ends when the program closes it, for whatever reason.
        val input = FileInputStream("/proc/self/fd/$reader")
        call("close", reader)
        thread(isDaemon = true) {
            input.use { it.read() }
            delays -= delay
        }
    }

    private fun text(text: String) = arena.allocateFrom(text)

    /** Calls a function that returns a number. If it takes any number of arguments, only so many are [fixed]. */
    private fun call(name: String, vararg arguments: Any, fixed: Int? = null): Int {
        val types = arguments.map<Any, MemoryLayout> {
            when (it) {
                is Int -> JAVA_INT
                is Long -> JAVA_LONG
                is Byte -> JAVA_BYTE
                else -> ADDRESS
            }
        }
        val function = systemd.find(name).or { linker.defaultLookup().find(name) }.orElseThrow()
        val descriptor = FunctionDescriptor.of(JAVA_INT, *types.toTypedArray())
        val options = if (fixed == null) emptyArray() else arrayOf(Linker.Option.firstVariadicArg(fixed))
        val result = linker.downcallHandle(function, descriptor, *options).invokeWithArguments(*arguments) as Int
        check(result >= 0) { "$name: $result" }
        return result
    }

    /** The bus is gone too, as if it had crashed. */
    override fun close() {
        if (isClosed) return
        isClosed = true
        loop.join()
        daemon.destroy()
        daemon.waitFor()
        arena.close()
    }

    private companion object {
        const val MANAGER = "org.freedesktop.login1.Manager"
        const val EINPROGRESS = 115
    }
}
