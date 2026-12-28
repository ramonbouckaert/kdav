package io.bouckaert.kdav.fuse.file

/**
 * Gives memory back that nobody needs anymore. Java does that by itself only when there is no room for more. Until
 * then it has all that it may have, and keeps that for as long as programs do nothing with the files.
 */
internal class Housekeeping(
    private val files: RemoteFiles,
    private val used: () -> Long = { Runtime.getRuntime().run { totalMemory() - freeMemory() } },
    private val collect: () -> Unit = System::gc,
) {
    /** How much was in use after the last time. */
    private var needed = 0L

    /** Whether there can still be something in that which nobody needs by now, like the list of a large folder. */
    private var isUnsure = false

    /** This stops everything for some 30 ms, but not if there is little to give back, like when nothing happens. */
    fun run() {
        val hasLess = files.forgetOld()
        val isWorthIt = hasLess || used() - needed >= WORTH_IT
        if (!isWorthIt && !isUnsure) return
        collect()
        needed = used()
        isUnsure = isWorthIt
    }

    private companion object {
        /** In bytes. */
        const val WORTH_IT = 4L shl 20
    }
}
