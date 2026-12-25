package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.engine.file.entityTag
import io.bouckaert.kdav.storage.engine.file.redirectOf
import io.bouckaert.kdav.storage.engine.part.FileVersions
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.engine.part.SyncStates
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Path
import java.util.UUID

/** Brings together what all the parts of a store know about a resource. What takes time is looked up when needed. */
internal class FileDescriber(
    private val fileSystem: FileSystem,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
    private val snapshots: SnapshotStore,
    private val syncStates: SyncStates,
    private val versions: FileVersions,
) : ResourceDescriber {
    private val permissions = fileSystem.permissions

    override fun describe(entry: Entry): Resource = describe(entry, metadata.of(entry))

    override fun describe(entry: Entry, recorded: Metadata): Resource =
        describe(entry, recorded, locks.inheritedBy(entry))

    override fun describeMember(member: Entry, inherited: List<Lock>): Resource =
        describe(member, metadata.of(member), inherited)

    private fun describe(entry: Entry, recorded: Metadata, inherited: List<Lock>): Resource {
        val redirect = redirectOf(entry) { recorded }
        val canHaveVersions = lazy {
            redirect == null && snapshots.datasetOf(if (entry.isDirectory) entry.path else entry.path.parent) != null
        }
        return Resource(
            isCollection = entry.isDirectory,
            created = entry.created.toInstant(),
            modified = entry.modified.toInstant(),
            length = if (entry.isDirectory) 0 else entry.size,
            etag = if (entry.isDirectory || redirect != null) null else entry.entityTag,
            contentType = recorded[Schema.contentType],
            redirect = redirect,
            orderingType = if (entry.isDirectory) recorded[Schema.order]?.type else null,
            locks = locks.on(entry, inherited, recorded),
            canChangePermissions = permissions.isOwn(entry),
            access = lazy { fileSystem.asUser { permissions.access(entry) } },
            permissions = lazy { fileSystem.asUser { permissions.of(entry) } },
            properties = lazy { recorded.readableProperties() },
            quota = lazy { if (entry.isDirectory) fileSystem.asUser { quotaOf(entry.path) } else null },
            id = lazy { fileSystem.asUser { idOf(entry) } },
            sync = lazy { if (entry.isDirectory) syncStates.of(entry.path) else null },
            canHaveVersions,
            versions = lazy { if (entry.isDirectory || !canHaveVersions.value) null else versions.of(entry) },
            hasOtherBindings = entry.isShared,
            isExecutable = if (entry.isDirectory || redirect != null) null else entry.isExecutable,
        )
    }

    /** Null if something else is now at the same path, or there is no way to find out. */
    private fun idOf(entry: Entry): UUID? = try {
        fileSystem.id(entry.path)?.takeIf { fileSystem.entry(entry.path)?.isSameFile(entry) == true }
    } catch (_: FileSystemException) {
        null
    }

    /** Null if [directory] has just been deleted. */
    private fun quotaOf(directory: Path): Quota? = try {
        fileSystem.quota(directory)
    } catch (_: IOException) {
        null
    }
}
