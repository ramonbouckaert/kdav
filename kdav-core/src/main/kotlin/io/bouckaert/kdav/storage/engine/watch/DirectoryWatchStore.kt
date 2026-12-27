package io.bouckaert.kdav.storage.engine.watch

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.WatchStore
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.ReservedNames
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Watches the directories of collections, for as long as somebody wants to know. */
internal class DirectoryWatchStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
) : WatchStore {
    override suspend fun watch(path: ResourcePath, use: suspend (changes: Flow<Unit>) -> Unit) {
        val signals = Channel<Unit>(Channel.CONFLATED)
        var watch: AutoCloseable? = null // set in there, because a result is lost if this is cancelled at that moment
        try {
            val directory = session.io {
                files.existing(path).also { directory ->
                    if (!directory.isDirectory) throw StoreException(Reason.NotFound)
                    // The watcher does not check this.
                    if (!isReadable(directory)) throw StoreException(Reason.NotPermitted)
                    watch = fileSystem.watcher.watch(directory.path) { name ->
                        // Uploads have hidden names until they are complete.
                        if (name == null || name !in ReservedNames) signals.trySend(Unit)
                    }
                }
            }
            use(changes(path, directory, signals))
        } finally {
            withContext(NonCancellable) { session.io { watch?.close() } }
        }
    }

    private fun changes(path: ResourcePath, directory: Entry, signals: ReceiveChannel<Unit>): Flow<Unit> = flow {
        while (true) {
            // Linux does not say if the directory itself is moved, or one that it is in.
            val signal = withTimeoutOrNull(CHECK_INTERVAL) { signals.receive() }
            if (!isStillAt(path, directory)) break
            if (signal == null) continue
            emit(Unit)
            delay(PAUSE)
        }
    }

    private suspend fun isStillAt(path: ResourcePath, directory: Entry): Boolean = try {
        session.io { files.find(path)?.let { it.isSameFile(directory) && isReadable(it) } == true }
    } catch (_: StoreException) {
        false // the user may not even look for it now
    }

    private fun isReadable(directory: Entry) =
        directory in paths && fileSystem.permissions.allows(directory, Access.Read)

    private companion object {
        val CHECK_INTERVAL = 30.seconds

        /** How long to wait after a change, so that many at once do not keep everybody busy. */
        val PAUSE = 1.seconds
    }
}
