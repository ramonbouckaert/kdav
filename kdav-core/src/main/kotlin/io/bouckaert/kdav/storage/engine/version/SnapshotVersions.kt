package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Version
import io.bouckaert.kdav.storage.Versions
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.file.entityTag
import io.bouckaert.kdav.storage.engine.part.FileVersions
import io.bouckaert.kdav.storage.engine.part.ReadableVersion
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.snapshot.VersionId
import io.bouckaert.kdav.uri.uuid
import java.nio.file.AccessDeniedException
import java.util.UUID

/** Describes what snapshots have of a file as versions of it. */
internal class SnapshotVersions(
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val histories: Histories,
) : FileVersions {
    private val permissions = fileSystem.permissions

    override fun of(file: Entry): Versions? {
        val history = histories.of(file) ?: return null
        val isCheckedIn = histories.isCheckedIn(file, history)
        val path = files.pathOf(file)
        val all = history.versions.associateWith { version(path, it, history, isCheckedIn) }
        return Versions(all.values.toList(), all.getValue(history.latest), isCheckedIn)
    }

    /** All versions in [history], which was found by one of them at [path]. The file can have gone since. */
    fun allIn(history: FileHistory, path: ResourcePath): List<Version> {
        val file = try {
            fileSystem.asServer { files.find(path) }?.takeIf { isSameFile(it, history.latest.state.entry) }
        } catch (_: AccessDeniedException) {
            null
        }
        val isCheckedIn = file == null || histories.isCheckedIn(file, history)
        return history.versions.map { version(path, it, history, isCheckedIn) }
    }

    /** Whether what is [present] is the file that [saved] is from. A snapshot has another device number. */
    private fun isSameFile(present: Entry, saved: Entry) =
        present.inode == saved.inode && present.created == saved.created

    override fun readable(path: ResourcePath, version: String): ReadableVersion {
        val history = histories.with(path, version) ?: throw StoreException(Reason.NotFound)
        val saved = history.versions.first { it.id.toString() == version }
        return readable(path, saved, history)
    }

    /** Fails if the user may not read the version [saved]. */
    fun readable(path: ResourcePath, saved: SavedVersion, history: FileHistory): ReadableVersion {
        val resource = version(path, saved, history, isCheckedIn = true).resource
        if (Access.Read !in resource.access) throw StoreException(Reason.NotPermitted)
        return ReadableVersion(saved.state.entry, resource)
    }

    private fun version(path: ResourcePath, saved: SavedVersion, history: FileHistory, isCheckedIn: Boolean) = Version(
        saved.id.toString(),
        name = saved.state.snapshot.name.run { made?.toString() ?: label },
        resource(path, saved),
        predecessor = saved.predecessor?.id?.toString(),
        successors = history.successorsOf(saved).map { it.id.toString() },
        isCheckedOut = !isCheckedIn && saved === history.latest,
    )

    private fun resource(path: ResourcePath, saved: SavedVersion): Resource {
        val entry = saved.state.entry
        val recorded = saved.state.metadata
        return Resource(
            isCollection = false,
            created = entry.created.toInstant(),
            modified = entry.modified.toInstant(),
            length = entry.size,
            etag = entry.entityTag,
            contentType = recorded[Schema.contentType],
            redirect = null,
            orderingType = null,
            locks = emptyList(),
            canChangePermissions = false,
            access = lazy { fileSystem.asUser { accessTo(entry, path) } },
            permissions = lazy { fileSystem.asUser { permissions.of(entry) } },
            properties = lazy { recorded.readableProperties() },
            quota = lazyOf(null),
            id = lazy { idOf(path, saved.id) },
            sync = lazyOf(null),
            canHaveVersions = lazyOf(true),
            versions = lazyOf(null),
            isExecutable = entry.isExecutable,
        )
    }

    /**
     * What the user may do with a version. The permissions that it had then still count, because the snapshot has them
     * too. So do the present ones, so that taking away access to a file takes away its history.
     */
    private fun accessTo(entry: Entry, path: ResourcePath): Set<Access> {
        val canRead = permissions.allows(entry, Access.Read) && try {
            val present = files.find(path)
            present == null || !isSameFile(present, entry) || permissions.allows(present, Access.Read)
        } catch (_: AccessDeniedException) {
            false
        }
        return if (canRead) setOf(Access.Read) else emptySet()
    }

    /** A version is a resource of its own, and has a URL for each path of the file. */
    private fun idOf(path: ResourcePath, version: VersionId): UUID? {
        val store = fileSystem.asServer { fileSystem.id(files.root) }
        return store?.let { uuid(it, (listOf(version.toString()) + path.segments).joinToString("/").toByteArray()) }
    }
}
