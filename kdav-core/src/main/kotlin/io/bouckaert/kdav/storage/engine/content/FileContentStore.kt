package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.storage.ContentStore
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import org.w3c.dom.Element
import java.nio.channels.Channels
import java.nio.channels.WritableByteChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Path
import java.time.Instant
import javax.xml.namespace.QName

/** Collects what a client sends in a temporary file, and makes a resource of it when it is complete. */
internal class FileContentStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
    private val ordering: MemberOrdering,
    private val updates: FileUpdates,
) : ContentStore {
    override suspend fun put(
        path: ResourcePath,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        position: Position?,
        modified: Instant?,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult {
        val (target, isElsewhere) = session.io {
            val target = files.newMember(path)
            // Checked again when the upload is complete. Checking now saves a pointless upload.
            val existing = fileSystem.entry(target)
            locks.requireToken(existing ?: files.existing(target.parent), lockTokens)
            ordering.requirePlace(target, position, lockTokens)
            target to (existing != null && !fileSystem.permissions.canChange(target.parent))
        }
        val place = if (isElsewhere) files.temporaryMember(temporaryDirectory) else files.temporarySibling(target)
        val file = UploadFile(place, isElsewhere, fileSystem)
        val upload = Upload(file, contentType, properties, lockTokens, position, modified)
        return receive(upload, write) { commit(upload, target, check) }
    }

    override suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        position: Position?,
        modified: Instant?,
        check: (Resource) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): Member {
        val directory = session.io {
            val directory = files.existing(collection)
            if (!directory.isDirectory) throw StoreException(Reason.ParentNotFound)
            locks.requireToken(directory, lockTokens)
            // Checked again when the upload is complete, with the name that the file gets.
            ordering.requirePlace(files.temporaryMember(directory.path), position, lockTokens)
            directory
        }
        val file = UploadFile(files.temporaryMember(directory.path), isElsewhere = false, fileSystem)
        val upload = Upload(file, contentType, properties, lockTokens, position, modified)
        return receive(upload, write) {
            names.firstNotNullOf { name ->
                val target = files.placeOf(directory, (collection / name).name)
                val isPossible = target != null && !fileSystem.exists(target)
                val result = if (isPossible) create(upload, target) { check(describer.describe(it)) } else null
                result?.let { Member(name, it.resource) }
            }
        }
    }

    /**
     * Runs [commit] when the upload is complete. [write] can move to another thread while it waits for the
     * client, so it must not run with the user's file permissions. The file is already open by then.
     */
    private suspend fun <T> receive(
        upload: Upload,
        write: suspend (WritableByteChannel) -> Unit,
        commit: () -> T,
    ): T = session.receive {
        try {
            upload.file.create().use { file ->
                val buffered = Channels.newOutputStream(file).buffered(WRITE_SIZE)
                write(Channels.newChannel(buffered))
                buffered.flush()
            }
            fileSystem.asUser(commit)
        } finally {
            upload.file.delete()
        }
    }

    private fun commit(upload: Upload, target: Path, check: (Resource?) -> Unit): PutResult {
        while (true) {
            val existing = fileSystem.entry(target)
            if (existing == null && upload.file.isElsewhere) throw StoreException(Reason.NotPermitted)
            val result =
                if (existing == null) create(upload, target) { check(null) } else overwrite(upload, existing, check)
            if (result != null) return result
        }
    }

    /** Returns null if something else has just taken the name. */
    private fun create(upload: Upload, target: Path, check: (parent: Entry) -> Unit): PutResult? {
        val parent = files.existing(target.parent)
        val file = upload.file.path
        coordinator.change(parent) {
            check(parent)
            locks.requireToken(parent, upload.lockTokens)
            record(upload, file)
            upload.modified?.let { updates.setModified(file, it) }
            val isCreated = ordering.placing(parent, target, files.existing(file), upload.position, isDone = { it }) {
                link(target, file)
            }
            return if (isCreated) PutResult(true, describer.describe(files.existing(target))) else null
        }
    }

    /** Makes [target] another path of [file]. Returns false if there is already a resource there. */
    private fun link(target: Path, file: Path): Boolean = try {
        fileSystem.link(target, file) // unlike a rename, this fails if the target exists
        true
    } catch (e: FileAlreadyExistsException) {
        if (fileSystem.entry(target) == null) throw StoreException(Reason.Forbidden, e) // a symlink or special file
        false
    }

    /** Returns null if [existing] has just been deleted or replaced. */
    private fun overwrite(upload: Upload, existing: Entry, check: (Resource?) -> Unit): PutResult? {
        if (existing.isDirectory) throw StoreException(Reason.IsCollection)
        // Before holding up other changes, because it can take a while.
        upload.file.openToRead().use { updates.requireRoom(it, existing) }
        val parent = if (upload.position == null) null else files.existing(existing.path.parent)
        return coordinator.change(listOfNotNull(existing, parent)) {
            val current = fileSystem.entry(existing.path)
            if (current == null || !current.isSameFile(existing)) {
                null
            } else {
                check(describer.describe(current))
                locks.requireToken(current, upload.lockTokens)
                parent?.let { locks.requireToken(it, upload.lockTokens) }
                ordering.updating(current, upload.position) { overwrite(upload, current) }
                PutResult(false, describer.describe(files.existing(current.path)))
            }
        }
    }

    private fun overwrite(upload: Upload, current: Entry) {
        metadata.write(current.path, Schema.redirect, null)
        record(upload, current.path)
        upload.file.openToRead().use { updates.replaceContent(it, current) }
        try {
            // The client's time counts, even if it makes the file older.
            upload.modified?.let { updates.setModified(current.path, it) }
        } catch (_: FileSystemException) {
            // Only the file's owner may do this. The content is already written, so carry on.
        }
    }

    /** Records what the client said about the content with [file]. */
    private fun record(upload: Upload, file: Path) {
        upload.contentType?.let { metadata.write(file, Schema.contentType, it) }
        if (upload.properties.isNotEmpty()) {
            metadata.writeProperties(file, metadata.readAnyway(file).properties() + upload.properties)
        }
    }

    private companion object {
        /** Near a quota, ZFS makes every write wait for the disk, so many small ones would take minutes. */
        const val WRITE_SIZE = 256 * 1024

        /** Where uploads go if they cannot be next to the file that they are for. */
        val temporaryDirectory: Path = Path.of(System.getProperty("java.io.tmpdir"))
    }
}
