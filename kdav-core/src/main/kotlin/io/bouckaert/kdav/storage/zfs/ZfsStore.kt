package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.engine.SharedParts
import io.bouckaert.kdav.storage.engine.StorageEngine
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.time.InstantSource

/**
 * Serves a directory on a ZFS dataset. Collections are directories and other resources are regular
 * files. Symlinks and special files are not served, so nothing outside that directory is reachable. To act as other
 * Linux users, the dispatcher must not use virtual threads.
 */
public class ZfsStore internal constructor(
    root: Path,
    dispatcher: CoroutineDispatcher,
    clock: InstantSource,
    snapshots: SnapshotStore,
) : ResourceStore by StorageEngine(
    SharedParts(realDirectory(root), snapshots, dispatcher, clock),
    ZfsFileSystem(user = null, StoredNames()),
) {
    public constructor(
        root: Path,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: InstantSource = InstantSource.system(),
    ) : this(root, dispatcher, clock, Snapshots())

    private companion object {
        /**
         * The real path of the directory at [path]. Fails if there is none, or if it is not on ZFS. It also fails if
         * Java cannot use most names of files. It takes them for whatever the locale says when it starts. Without one,
         * that is ASCII, and nothing can change it later.
         */
        fun realDirectory(path: Path): Path {
            val encoding = System.getProperty("sun.jnu.encoding")
            require(Charset.forName(encoding) == Charsets.UTF_8) {
                "The names of files have to be UTF-8, but the locale says $encoding. Start kdav with LC_ALL=C.UTF-8"
            }
            val root = path.toRealPath()
            require(Files.isDirectory(root)) { "$path is not a directory" }
            val type = Files.getFileStore(root).type()
            require(type == "zfs") { "$path is on $type, not ZFS" }
            return root
        }
    }
}
