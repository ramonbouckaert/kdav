package io.bouckaert.kdav.storage.engine.sync

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Change
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Sync
import io.bouckaert.kdav.storage.SyncResult
import io.bouckaert.kdav.storage.SyncStore
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.SyncStates
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import java.nio.file.Path

/** Makes snapshots for sync tokens, and compares those to find out about changes. */
internal class SnapshotSyncStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val metadata: MetadataStore,
    private val snapshots: SnapshotStore,
) : SyncStore, SyncStates {
    override suspend fun changes(path: ResourcePath, token: String?, recurse: Boolean, limit: Int): SyncResult? =
        session.io {
            val directory = files.find(path)?.takeIf { it.isDirectory } ?: throw StoreException(Reason.NotFound)
            paths.require(directory, Privilege.ReadProperties)
            syncOf(directory.path)?.changes(token, recurse, limit)?.let { result ->
                val changes = result.differences.map {
                    Change(ResourcePath(path.segments + it.path), it.isDirectory, it.kind)
                }
                SyncResult(changes, result.token.toString(), result.isComplete)
            }
        }

    /** Finds out about the changes in [directory] as the user, whenever it is asked. */
    override fun of(directory: Path): Sync? = fileSystem.asUser { syncOf(directory) }?.let { sync ->
        object : Sync {
            override val token: String get() = fileSystem.asUser { sync.token }

            override fun isCurrent(token: String): Boolean = fileSystem.asUser { sync.isCurrent(token) }
        }
    }

    private fun syncOf(directory: Path): CollectionSync? {
        val dataset = snapshots.datasetOf(directory) ?: return null
        val mounts = fileSystem.mountsWithin(directory)
        val comparison = Comparison(
            fileSystem,
            mounts.map { mount -> directory.relativize(mount).map { it.toString() } }.toSet(),
            // An entry can be from a snapshot, which has another path.
            isAllowed = { path ->
                paths.allows(path.fold(directory, Path::resolve), isDirectory = true, Privilege.ReadProperties)
            },
            isReadable = { fileSystem.permissions.allows(it, Access.Read) },
            metadata = { settableIn(it) },
        )
        return CollectionSync(fileSystem, snapshots, dataset, directory, comparison)
    }

    /**
     * What clients can set in the metadata of [entry], and which version of a file it is. If the user may not read it,
     * there is only the version.
     */
    private fun settableIn(entry: Entry): Metadata =
        metadata.of(entry).filter { Schema.isCopied(it) || it == Schema.version.name }
}
