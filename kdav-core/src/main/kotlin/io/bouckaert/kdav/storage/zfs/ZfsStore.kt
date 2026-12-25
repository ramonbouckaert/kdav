package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.engine.SharedParts
import io.bouckaert.kdav.storage.engine.StorageEngine
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import java.nio.file.Path
import java.time.InstantSource

/**
 * Serves a directory on a ZFS dataset. Collections are directories and other resources are regular
 * files. Symlinks and special files are not served, so nothing outside that directory is reachable. To act as other
 * Linux users, the dispatcher must not use virtual threads.
 */
public class ZfsStore private constructor(private val engine: StorageEngine) : ResourceStore by engine {
    public constructor(
        root: Path,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: InstantSource = InstantSource.system(),
    ) : this(root, dispatcher, clock, Snapshots())

    internal constructor(
        root: Path,
        dispatcher: CoroutineDispatcher,
        clock: InstantSource,
        snapshots: SnapshotStore,
    ) : this(
        StorageEngine(
            SharedParts(realDirectory(root), snapshots, dispatcher, clock),
            ZfsFileSystem(user = null, StoredNames()),
        ),
    )

    override fun actingAs(user: User): ZfsStore = ZfsStore(engine.actingAs(user))

    private companion object {
        /** The real path of the directory at [path]. Fails if there is none, or if it is not on ZFS. */
        fun realDirectory(path: Path): Path {
            val root = path.toRealPath()
            require(Files.isDirectory(root)) { "$path is not a directory" }
            val type = Files.getFileStore(root).type()
            require(type == "zfs") { "$path is on $type, not ZFS" }
            return root
        }
    }
}
