package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.engine.SharedParts
import io.bouckaert.kdav.storage.engine.StorageEngine
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import io.bouckaert.kdav.storage.zfs.Snapshots
import io.bouckaert.kdav.storage.zfs.StoredNames
import io.bouckaert.kdav.storage.zfs.ZfsFileSystem
import kotlinx.coroutines.Dispatchers
import java.nio.file.Path
import java.time.InstantSource

/** What the [testStore] uses. A test can delegate to it, and do something else at the moment that matters. */
internal fun testFileSystem(): FileSystem = ZfsFileSystem(user = null, StoredNames())

/** The same as the [testStore], but with a file system or snapshots that a test has changed. */
internal fun changedStore(
    directory: Path,
    fileSystem: FileSystem = testFileSystem(),
    snapshots: SnapshotStore = Snapshots(snapshotPrefix(directory)),
): ResourceStore = StorageEngine(
    SharedParts(directory.toRealPath(), snapshots, Dispatchers.IO, InstantSource.system()),
    fileSystem,
)
