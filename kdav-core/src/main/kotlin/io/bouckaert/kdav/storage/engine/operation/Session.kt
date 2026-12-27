package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.FileSystem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileSystemException

/** Runs what a user asks for on threads that can wait for the file system, and says what it means if that fails. */
internal class Session(private val dispatcher: CoroutineDispatcher, private val files: FileSystem) {
    /** Runs [block] with the user's own file permissions. */
    suspend fun <T> io(block: () -> T): T = withContext(dispatcher) { translate { files.asUser(block) } }

    /**
     * Runs [open] like [io], and returns what it has opened. If this is cancelled at that moment, nobody would get that,
     * so then this runs [close] with it.
     */
    suspend fun <T : Any> open(close: (T) -> Unit, open: () -> T): T {
        var opened: T? = null
        try {
            return io { open().also { opened = it } }
        } catch (e: Throwable) {
            opened?.let { closeAnyway(it, close) }
            throw e
        }
    }

    /** Runs [use] with what [open] has opened, and then [close], even if this is cancelled. */
    suspend fun <T : Any> whileOpen(open: () -> T, close: (T) -> Unit, use: suspend (T) -> Unit) {
        val opened = open(close, open)
        try {
            use(opened)
        } finally {
            closeAnyway(opened, close)
        }
    }

    private suspend fun <T : Any> closeAnyway(opened: T, close: (T) -> Unit) =
        withContext(NonCancellable) { io { close(opened) } }

    /**
     * Runs [block], which can move to another thread while it waits for the client. File permissions belong to a
     * thread, so it has those of the server, and has to use [FileSystem.asUser] for everything it does with files.
     */
    suspend fun <T> receive(block: suspend () -> T): T = withContext(dispatcher) { translate { block() } }

    private inline fun <T> translate(block: () -> T): T = try {
        block()
    } catch (e: FileSystemException) {
        throw StoreException(files.reasonFor(e), e)
    } catch (e: IOException) {
        // Channels report a full disk as a plain IOException. Anything else is not ours to interpret.
        val reason = files.reasonFor(e)
        if (reason != Reason.DiskFull && reason != Reason.QuotaExceeded) throw e
        throw StoreException(reason, e)
    }
}
