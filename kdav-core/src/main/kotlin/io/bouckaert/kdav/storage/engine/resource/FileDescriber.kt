package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.entityTag
import io.bouckaert.kdav.storage.engine.file.redirectOf
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.engine.part.SyncStates
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Path
import java.util.UUID

/** Brings together what all the parts of a store know about a resource. What takes time is looked up when needed. */
internal class FileDescriber(
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
    private val syncStates: SyncStates,
) : ResourceDescriber {
    private val permissions = fileSystem.permissions

    override fun describe(entry: Entry): Resource = describe(entry, metadata.of(entry))

    override fun describe(entry: Entry, recorded: Metadata): Resource =
        describe(entry, recorded, locks.inheritedBy(entry))

    override fun describeMember(member: Entry, inherited: List<Lock>): Resource =
        describe(member, metadata.of(member), inherited)

    private fun describe(entry: Entry, recorded: Metadata, inherited: List<Lock>): Resource {
        val redirect = redirectOf(entry) { recorded }
        val isAllowed = entry in paths
        val granted = lazy { fileSystem.asUser { permissions.access(entry) } }
        return Resource(
            isCollection = entry.isDirectory,
            created = entry.created.toInstant(),
            modified = entry.modified.toInstant(),
            length = if (entry.isDirectory) 0 else entry.size,
            etag = if (entry.isDirectory || redirect != null) null else entry.entityTag(recorded),
            contentType = recorded[Schema.contentType],
            redirect = redirect,
            orderingType = if (entry.isDirectory) recorded[Schema.order]?.type else null,
            locks = locks.on(entry, inherited, recorded),
            canChangePermissions = isAllowed && permissions.isOwn(entry),
            access = if (isAllowed) granted else lazyOf(emptySet()),
            permissions = lazy { fileSystem.asUser { permissions.of(entry) } },
            properties = lazy { recorded.readableProperties() },
            quota = lazy { if (entry.isDirectory) fileSystem.asUser { quotaOf(entry.path) } else null },
            id = lazy { fileSystem.asUser { idOf(entry) } },
            sync = lazy { if (entry.isDirectory) syncStates.of(entry.path) else null },
            hasOtherBindings = entry.isShared,
            isExecutable = if (entry.isDirectory || redirect != null) null else entry.isExecutable,
            canChangeMembers = lazy { Access.Write in granted.value },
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
