package io.bouckaert.kdav.fuse.sleep

import java.io.IOException

/**
 * The part of systemd that puts the computer to sleep, as its
 * [manual](https://www.freedesktop.org/software/systemd/man/latest/org.freedesktop.login1.html) describes it.
 */
internal class Logind(private val systemd: SystemdLibrary) : SleepManager {
    private val bus = systemd.openSystemBus()

    init {
        val rule = "type='signal',interface='$MANAGER',member='PrepareForSleep'"
        try {
            systemd.forget(systemd.call(bus, addMatch, rule))
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    /** What the signal itself says can be too old, or come from anybody. */
    override fun isGoingToSleep(): Boolean = systemd.isTrue(bus, preparingForSleep)

    override fun delay(): AutoCloseable? = try {
        // The answer has a file in it, and logind waits until that is closed.
        val answer = systemd.call(bus, inhibit, "sleep", "kdav-fuse", "Programs must not wait for the server", "delay")
        AutoCloseable { systemd.forget(answer) }
    } catch (_: IOException) {
        null
    }

    override fun await() = systemd.awaitMessage(bus)

    override fun close() = systemd.close(bus)

    private companion object {
        const val SERVICE = "org.freedesktop.login1"
        const val PATH = "/org/freedesktop/login1"
        const val MANAGER = "$SERVICE.Manager"
        const val BUS = "org.freedesktop.DBus"

        val inhibit = SystemdLibrary.Member(SERVICE, PATH, MANAGER, "Inhibit")
        val preparingForSleep = SystemdLibrary.Member(SERVICE, PATH, MANAGER, "PreparingForSleep")
        val addMatch = SystemdLibrary.Member(BUS, "/org/freedesktop/DBus", BUS, "AddMatch")
    }
}
