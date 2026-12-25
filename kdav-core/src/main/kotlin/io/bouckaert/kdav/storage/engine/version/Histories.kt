package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.file.redirectOf
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.ReservedNames
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import io.bouckaert.kdav.storage.metadata.snapshot.VersionId
import java.nio.file.FileSystemException
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** Finds the histories of files in snapshots. This is done as the server, whatever the user may see. */
internal class Histories(
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val metadata: MetadataStore,
    private val snapshots: SnapshotStore,
) {
    /** Null if there are no versions of [file]. */
    fun of(file: Entry): FileHistory? = at(file.path, file.inode)[file.created]

    /** The history that the [version] with this ID is in, if there was one at [path]. */
    fun with(path: ResourcePath, version: String): FileHistory? {
        val id = VersionId.parse(version)
        if (id == null || path.isRoot || path.segments.any { it in ReservedNames }) return null
        val place = files.placeNamed(fileSystem.asServer { files.stored(path) })
        return at(place, id.inode).values.find { history -> history.versions.any { it.id == id } }
    }

    /** Whether [file] is the same as the latest version in its [history]. */
    fun isCheckedIn(file: Entry, history: FileHistory): Boolean =
        fileSystem.asServer { metadataOfVersion(file) }?.let { history.isLatest(fingerprint(file, it)) } == true

    /** What a version of [entry] has besides the content. Null if it is not an ordinary file, or cannot be read. */
    fun metadataOfVersion(entry: Entry): Metadata? = try {
        val recorded = metadata.read(entry.path)
        if (redirectOf(entry) { recorded } == null) recorded.filter(Schema::isVersioned) else null
    } catch (_: FileSystemException) {
        null
    }

    /** The histories of the files with this [inode] that snapshots have at [path], by when they were created. */
    private fun at(path: Path, inode: Long): Map<FileTime, FileHistory> = fileSystem.asServer {
        val dataset = snapshots.datasetOf(path.parent)
        val saved = dataset?.let { snapshots.withVersionsOf(it, inode) }.orEmpty().mapNotNull { snapshot ->
            entryIn(snapshot, path)?.takeIf { !it.isDirectory && it.inode == inode }?.let { snapshot to it }
        }
        saved.groupBy { (_, entry) -> entry.created }.mapNotNull { (created, states) ->
            // While that time stays the same, so does everything else.
            val recorded = states.distinctBy { (_, entry) -> entry.changed }
                .associate { (_, entry) -> entry.changed to metadataOfVersion(entry) }
            val known = states.mapNotNull { (snapshot, entry) ->
                recorded[entry.changed]?.let { SavedState(snapshot, entry, it) }
            }
            if (known.isEmpty()) null else created to FileHistory(known)
        }.toMap()
    }

    /** What was at [path] in the [snapshot]. Null if there was nothing, or it cannot be read. */
    private fun entryIn(snapshot: Snapshot, path: Path): Entry? = try {
        val mountPoint = snapshot.dataset.mountPoint
        var entry = fileSystem.entry(snapshot.path(mountPoint))
        for (name in mountPoint.relativize(path)) {
            entry = entry?.takeIf { it.isDirectory }?.let { fileSystem.entry(it.path.resolve(name)) }
        }
        entry
    } catch (_: FileSystemException) {
        null
    }
}
