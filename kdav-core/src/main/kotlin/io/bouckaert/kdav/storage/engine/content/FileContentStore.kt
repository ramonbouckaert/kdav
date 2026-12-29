package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.ContentStore
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.file.newVersion
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.operation.changeIfOwner
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.undoing
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.ReservedNames
import io.bouckaert.kdav.storage.metadata.Schema
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/** Collects what a client sends in a temporary file, and makes a resource of it when it is complete. */
internal class FileContentStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
    private val ordering: MemberOrdering,
    private val updates: FileUpdates,
    private val hidden: HiddenPlaces,
) : ContentStore {
    override suspend fun put(
        path: ResourcePath,
        upload: Upload,
        lockTokens: Set<String>,
        position: Position?,
        check: (Resource?) -> Unit,
    ): PutResult {
        val (target, isElsewhere) = session.io {
            val target = files.newMember(path)
            // Checked again when the upload is complete. Checking now saves a pointless upload.
            val existing = fileSystem.entry(target)
            paths.require(target, false, if (existing == null) Privilege.Bind else Privilege.WriteContent)
            if (existing == null) requireStart(upload)
            locks.requireToken(existing ?: files.existing(target.parent), lockTokens)
            ordering.requirePlace(target, position, lockTokens)
            target to (existing != null && !fileSystem.permissions.canChange(target.parent))
        }
        return receive(if (isElsewhere) temporaryDirectory else target.parent, isElsewhere, upload) { file ->
            commit(Received(upload, file, lockTokens, position), target, check)
        }
    }

    override suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        upload: Upload,
        lockTokens: Set<String>,
        position: Position?,
        check: (Resource) -> Unit,
    ): Member {
        val directory = session.io {
            val directory = files.existing(collection)
            if (!directory.isDirectory) throw StoreException(Reason.ParentNotFound)
            locks.requireToken(directory, lockTokens)
            // Checked again when the upload is complete, with the name that the file gets.
            ordering.requirePlace(directory.path.resolve(ReservedNames.temporary()), position, lockTokens)
            directory
        }
        val own = HiddenChange { fileSystem.entry(directory.path)?.modified }
        val create = { file: UploadFile -> coordinator.change(directory) { own.during { file.create() } } }
        return receive(directory.path, isElsewhere = false, upload, create) { file ->
            val received = Received(upload, file, lockTokens, position)
            names.firstNotNullOf { name ->
                val target = files.placeOf(directory, (collection / name).name)
                val isPossible = target != null && !fileSystem.exists(target)
                // If this is not allowed, it does not go on with other names, because there is no end to them.
                val result =
                    if (isPossible) create(received, target) { check(describer.describe(own.undoneIn(it))) } else null
                result?.let { Member(name, it.resource) }
            }
        }
    }

    /**
     * Receives an [upload] in a hidden file in [directory], and runs [commit] with that when it is complete. Writing it
     * can move to another thread while it waits for the client, so that must not run with the user's file permissions.
     * The file is already open by then.
     */
    private suspend fun <T> receive(
        directory: Path,
        isElsewhere: Boolean,
        upload: Upload,
        create: (UploadFile) -> FileChannel = UploadFile::create,
        commit: (UploadFile) -> T,
    ): T = session.receive {
        hidden.within(directory).use { place ->
            val file = UploadFile(place.path, isElsewhere, fileSystem)
            create(file).use { content ->
                val buffered = Channels.newOutputStream(content).buffered(WRITE_SIZE)
                upload.write(Channels.newChannel(buffered))
                buffered.flush()
            }
            fileSystem.asUser { commit(file) }
        }
    }

    private fun commit(received: Received, target: Path, check: (Resource?) -> Unit): PutResult {
        while (true) {
            val existing = fileSystem.entry(target)
            if (existing == null && received.file.isElsewhere) throw StoreException(Reason.NotPermitted)
            val result =
                if (existing == null) create(received, target) { check(null) } else overwrite(received, existing, check)
            if (result != null) return result
        }
    }

    /** Fails if the [upload] is for a part of a file that has something before it, because there is no file. */
    private fun requireStart(upload: Upload) {
        if (upload.offset != null && upload.offset.of(size = 0) > 0) throw StoreException(Reason.NotFound)
    }

    /** Returns null if something else has just taken the name. */
    private fun create(received: Received, target: Path, check: (parent: Entry) -> Unit): PutResult? {
        paths.require(target, isDirectory = false, Privilege.Bind)
        requireStart(received.upload)
        val file = received.file.path
        coordinator.change(files.pathOf(target.parent)) { parent ->
            check(parent)
            locks.requireToken(parent, received.lockTokens)
            record(received, file, Metadata(emptyMap()))
            received.upload.modified?.let { updates.setModified(file, it) }
            val isCreated = ordering.placing(parent, target, files.existing(file), received.position, isDone = { it }) {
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
        // Perhaps it is a symlink or special file.
        if (fileSystem.entry(target) == null) throw StoreException(Reason.NameNotAllowed, e)
        false
    }

    /** Returns null if [existing] has just been deleted or replaced. */
    private fun overwrite(received: Received, existing: Entry, check: (Resource?) -> Unit): PutResult? {
        if (existing.isDirectory) throw StoreException(Reason.IsCollection)
        paths.require(existing, Privilege.WriteContent)
        // Before holding up other changes, because it can take a while.
        received.file.openToRead().use { updates.requireRoom(it, existing, received.upload.offset) }
        val parent = if (received.position == null) null else files.existing(existing.path.parent)
        return coordinator.change(listOfNotNull(existing, parent)) {
            val current = fileSystem.entry(existing.path)
            if (current == null || !current.isSameFile(existing)) {
                null
            } else {
                val recorded = metadata.readAnyway(current.path)
                check(describer.describe(current, recorded))
                locks.requireToken(current, received.lockTokens)
                parent?.let { locks.requireToken(it, received.lockTokens) }
                ordering.updating(current, received.position) { overwrite(received, current, recorded) }
                PutResult(false, describer.describe(files.existing(current.path)))
            }
        }
    }

    /** Replaces the content of [current]. If that fails, what is [recorded] about it is put back. */
    private fun overwrite(received: Received, current: Entry, recorded: Metadata) {
        try {
            metadata.write(current.path, Schema.redirect, null)
            record(received, current.path, recorded)
            received.file.openToRead().use { updates.replaceContent(it, current, received.upload.offset) }
        } catch (e: Exception) {
            for (field in replacedFields) e.undoing { metadata.restore(current.path, field, recorded) }
            throw e
        }
        // The client's time counts, even if it makes the file older.
        received.upload.modified?.let { changeIfOwner { updates.setModified(current.path, it) } }
    }

    /** Records what the client said about the content with [file], where this is what is [recorded] so far. */
    private fun record(received: Received, file: Path, recorded: Metadata) {
        received.upload.contentType?.let { metadata.write(file, Schema.contentType, it) }
        if (received.upload.modified != null) metadata.write(file, Schema.version, newVersion())
        if (received.upload.properties.isNotEmpty()) {
            metadata.writeProperties(file, recorded.properties() + received.upload.properties)
        }
    }

    /** A complete [upload], the hidden [file] with its content, and the rest of what the request says. */
    private class Received(
        val upload: Upload,
        val file: UploadFile,
        val lockTokens: Set<String>,
        val position: Position?,
    )

    /**
     * The hidden file that an upload goes to. One that [isElsewhere] is in the server's own temporary directory,
     * because the user may change the file that it is for but not add anything to the directory that it is in.
     */
    private class UploadFile(val path: Path, val isElsewhere: Boolean, private val fileSystem: FileSystem) {
        fun create(): FileChannel = asOwner { fileSystem.create(path, isPrivate = isElsewhere) }

        fun openToRead(): FileChannel = asOwner { fileSystem.openToRead(path) }

        private fun <T> asOwner(block: () -> T): T =
            if (isElsewhere) fileSystem.asServer(block) else fileSystem.asUser(block)
    }

    /**
     * The change that an upload makes to a collection before there is a new member: its hidden file is in there.
     * Clients do not know of that file, so their conditions must not fail because of it. [modified] says when the
     * collection was modified.
     */
    private class HiddenChange(private val modified: () -> FileTime?) {
        private var before: FileTime? = null
        private var after: FileTime? = null

        /** Runs [change], which is this one. Others have to be held off, so that they are not taken for it. */
        fun <T> during(change: () -> T): T {
            before = modified()
            return change().also { after = modified() }
        }

        /** What the [collection] would be without this. If somebody else has changed it since, that counts. */
        fun undoneIn(collection: Entry): Entry =
            before?.takeIf { collection.modified == after }?.let { collection.modifiedAt(it) } ?: collection
    }

    private companion object {
        /** What an upload can change besides the content. */
        val replacedFields =
            listOf(Schema.redirect, Schema.contentType, Schema.version, Schema.properties, Schema.language)

        /** Near a quota, ZFS makes every write wait for the disk, so many small ones would take minutes. */
        const val WRITE_SIZE = 256 * 1024

        /** Where uploads go if they cannot be next to the file that they are for. */
        val temporaryDirectory: Path = Path.of(System.getProperty("java.io.tmpdir"))
    }
}
