package io.bouckaert.kdav.storage.engine.version

import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Version
import io.bouckaert.kdav.storage.VersionStore
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.ReadableVersion
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import io.bouckaert.kdav.storage.metadata.snapshot.VersionId
import org.slf4j.LoggerFactory
import java.io.IOException

/** Keeps versions by making snapshots, which are never destroyed. */
internal class SnapshotVersionStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val updates: FileUpdates,
    private val snapshots: SnapshotStore,
    private val histories: Histories,
    private val versions: SnapshotVersions,
) : VersionStore {
    override suspend fun versions(path: ResourcePath, version: String): List<Version> = session.io {
        histories.with(path, version)?.let { versions.allIn(it, path) }.orEmpty()
    }

    override suspend fun addVersion(
        path: ResourcePath,
        lockTokens: Set<String>,
        isWanted: (Resource) -> Boolean,
    ): Version? = session.io {
        val file = files.existing(path)
        histories.of(file) // this can take a while the first time, so not while holding up others
        coordinator.changeFound(file) { current ->
            val resource = describer.describe(current)
            val isWantedNow = isWanted(resource)
            locks.requireToken(current, lockTokens)
            if (Access.Write !in resource.access) throw StoreException(Reason.NotPermitted)
            if (!isWantedNow) return@io null
            if (current.isDirectory || !resource.canHaveVersions) throw StoreException(Reason.Forbidden)
            // Without its properties there would be no telling later whether it has changed.
            if (fileSystem.asServer { histories.metadataOfVersion(current) } == null) {
                throw StoreException(Reason.NotPermitted)
            }
            keep(current)
            // Nothing holds off changes to the collections above. If one was moved, the snapshot has no such path, and
            // the latest version that is found there would be an earlier one.
            files.present(current)
            versions.of(current)?.current ?: throw StoreException(Reason.VersionNotKept)
        }
    }

    /** Makes a snapshot because of [file], which can be the same as the version [restored] again. */
    private fun keep(file: Entry, restored: VersionId? = null) {
        try {
            val dataset = snapshots.datasetOf(file.path.parent) ?: throw IOException("There cannot be snapshots")
            snapshots.createForVersion(dataset, file.inode, restored)
        } catch (e: IOException) {
            logger.warn("Could not keep a version of {}: {}", file.path, e.message)
            throw StoreException(Reason.VersionNotKept, e)
        }
    }

    override suspend fun restoreVersion(
        path: ResourcePath,
        version: String,
        lockTokens: Set<String>,
        check: (Resource) -> Unit,
    ): Resource = session.io {
        val file = files.existing(path)
        check(describer.describe(file))
        coordinator.changeFound(file) { current ->
            check(describer.describe(current))
            locks.requireToken(current, lockTokens)
            val history = if (current.isDirectory) null else histories.of(current)
            val wanted = history?.versions?.find { it.id.toString() == version }
            if (wanted == null || !histories.isCheckedIn(current, history)) throw StoreException(Reason.Forbidden)
            if (wanted !== history.latest) {
                restore(current, versions.readable(path, wanted, history), wanted.id, history)
            }
            describer.describe(files.existing(file.path))
        }
    }

    /** Makes [file] the same as [version] and keeps that in a snapshot, or leaves it as it was. */
    private fun restore(file: Entry, version: ReadableVersion, id: VersionId, history: FileHistory) {
        updates.update(version.entry, file, Schema::isVersioned)
        try {
            keep(file, id)
        } catch (e: StoreException) {
            // Nothing would show that this is an earlier version, so do not leave it half done.
            runCatching {
                updates.update(history.latest.state.entry, file, Schema::isVersioned)
                fileSystem.setModified(file.path, file.modified)
            }.onFailure { e.addSuppressed(it) }
            throw e
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(SnapshotVersionStore::class.java)!!
    }
}
