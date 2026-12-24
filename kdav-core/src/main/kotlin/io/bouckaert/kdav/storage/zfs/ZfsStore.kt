package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.CONTENT_LANGUAGE
import io.bouckaert.kdav.User
import io.bouckaert.kdav.XmlWriter
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davElement
import io.bouckaert.kdav.isContentLanguage
import io.bouckaert.kdav.parseDocument
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.LockResult
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.TransferResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.xml.sax.SAXException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.time.Duration
import java.time.InstantSource
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.xml.namespace.QName
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Serves a directory on a ZFS dataset. Collections are directories and other resources are regular
 * files. Symlinks and special files are not served, so nothing outside [root] is reachable. To act as other
 * Linux users, the dispatcher must not use virtual threads.
 */
public class ZfsStore private constructor(
    private val root: Path,
    private val dispatcher: CoroutineDispatcher,
    private val clock: InstantSource,
    /** Striped by inode, so all hard links to a file share a lock. */
    private val mutexes: Array<ReentrantLock>,
    /**
     * Held for reading during any change to a resource, and for writing while WebDAV locks change. Without
     * it, a lock could be granted between a change being allowed and being made.
     */
    private val changes: ReentrantReadWriteLock,
    /** The name of the user that this acts for. */
    private val user: String?,
    /** The Linux user to act as, unless that is the one that runs this process. */
    private val systemUser: SystemUser?,
) : ResourceStore {
    public constructor(
        root: Path,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: InstantSource = InstantSource.system(),
    ) : this(
        root.toRealPath(),
        dispatcher,
        clock,
        mutexes = Array(64) { ReentrantLock() },
        changes = ReentrantReadWriteLock(),
        user = null,
        systemUser = null,
    ) {
        require(Files.isDirectory(this.root)) { "$root is not a directory" }
        val type = Files.getFileStore(this.root).type()
        require(type == "zfs") { "$root is on $type, not ZFS" }
    }

    override fun actingAs(user: User): ZfsStore {
        val systemUser = user.systemUser
        require(systemUser == null || ThreadUser.canBe(systemUser)) {
            "kdav must be run by root to act as other Linux users"
        }
        val other = systemUser?.takeIf { it.id != SystemUser.process.id }
        return ZfsStore(root, dispatcher, clock, mutexes, changes, user.name, other)
    }

    override suspend fun find(path: ResourcePath): Resource? = io { resolve(path)?.let { resource(it) } }

    override suspend fun members(path: ResourcePath): List<Member> = io {
        val directory = resolve(path) ?: throw StoreException(Reason.NotFound)
        val inherited = locksOn(directory).filter { it.isInfinite }
        membersOf(directory).map { Member(it.name, resource(it, inherited)) }
    }

    private fun membersOf(directory: Entry): List<Entry> =
        Files.newDirectoryStream(directory.path).use { it.toList() }
            .filterNot { isReserved(it.fileName.toString()) }
            .sorted()
            .mapNotNull { stat(it) }

    override suspend fun open(path: ResourcePath): Content = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        if (entry.isDirectory) throw StoreException(Reason.IsCollection)
        // Held so that an overwrite cannot fall between reading the attributes and opening the file.
        lock(entry) {
            val current = statExisting(entry.path)
            val channel = FileChannel.open(entry.path, READ, NOFOLLOW_LINKS)
            Content(resource(current), Channels.newInputStream(channel))
        }
    }

    override suspend fun put(
        path: ResourcePath,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult {
        val target = io {
            newMember(path).also {
                // Checked again when the upload is complete. Checking now saves a pointless upload.
                requireToken(stat(it) ?: statExisting(it.parent), lockTokens)
            }
        }
        val upload = Upload(temporarySibling(target), contentType, properties, lockTokens)
        return receive(upload, write) { commit(upload, target, check) }
    }

    override suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        check: (Resource) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): Member {
        val directory = io {
            val directory = resolve(collection) ?: throw StoreException(Reason.NotFound)
            if (!directory.isDirectory) throw StoreException(Reason.ParentNotFound)
            directory.also { requireToken(it, lockTokens) }
        }
        val upload = Upload(temporaryMember(directory.path), contentType, properties, lockTokens)
        return receive(upload, write) {
            names.filterNot { isReserved(it) }.firstNotNullOf { name ->
                val target = directory.path.resolve((collection / name).name)
                val isTaken = Files.exists(target, NOFOLLOW_LINKS)
                val result = if (isTaken) null else create(upload, target) { check(resource(it)) }
                result?.let { Member(name, it.resource) }
            }
        }
    }

    /**
     * Runs [commit] when the upload is complete. [write] can move to another thread while it waits for the
     * client, so it must not run inside [asUser]. The file is already open by then.
     */
    private suspend fun <T> receive(
        upload: Upload,
        write: suspend (WritableByteChannel) -> Unit,
        commit: () -> T,
    ): T = withContext(dispatcher) {
        translate {
            try {
                asUser { FileChannel.open(upload.path, CREATE_NEW, WRITE) }.use { file ->
                    val buffered = Channels.newOutputStream(file).buffered(WRITE_SIZE)
                    write(Channels.newChannel(buffered))
                    buffered.flush()
                }
                asUser(commit)
            } finally {
                asUser { Files.deleteIfExists(upload.path) }
            }
        }
    }

    /** An upload, the metadata to record with it, and the lock tokens submitted with it. */
    private class Upload(
        val path: Path,
        val contentType: String?,
        val properties: Map<QName, Element>,
        val lockTokens: Set<String>,
    )

    private fun commit(upload: Upload, target: Path, check: (Resource?) -> Unit): PutResult {
        while (true) {
            val existing = stat(target)
            val result =
                if (existing == null) create(upload, target) { check(null) } else overwrite(upload, existing, check)
            if (result != null) return result
        }
    }

    /** Returns null if something else has just taken the name. */
    private fun create(upload: Upload, target: Path, check: (parent: Entry) -> Unit): PutResult? {
        val parent = statExisting(target.parent)
        change(parent) {
            check(parent)
            requireToken(parent, upload.lockTokens)
            writeAttributes(upload.path, upload)
            try {
                Files.createLink(target, upload.path) // unlike a rename, this fails if the target exists
            } catch (e: FileAlreadyExistsException) {
                if (stat(target) == null) throw StoreException(Reason.Forbidden, e) // a symlink or special file
                return null
            }
            return PutResult(true, resource(statExisting(target)))
        }
    }

    /** Returns null if [existing] has just been deleted or replaced. */
    private fun overwrite(upload: Upload, existing: Entry, check: (Resource?) -> Unit): PutResult? {
        if (existing.isDirectory) throw StoreException(Reason.IsCollection)
        requireRoom(upload.path) // before holding up other changes, because it can take a while
        return change(existing) {
            val current = stat(existing.path)
            if (current == null || !current.isSameFile(existing)) {
                null
            } else {
                check(resource(current))
                requireToken(current, upload.lockTokens)
                writeAttributes(current.path, upload)
                replaceContent(upload.path, current)
                PutResult(false, resource(statExisting(current.path)))
            }
        }
    }

    /**
     * Fails if there is no room for a second copy of [upload]. Running out while overwriting a file would
     * destroy the old content without storing the new, so if space is short, try with a spare file first.
     */
    private fun requireRoom(upload: Path) {
        val size = Files.size(upload)
        if (Files.getFileStore(upload).usableSpace / 2 > size) return // half, as the upload may not be counted yet
        val spare = temporarySibling(upload)
        try {
            FileChannel.open(upload, READ).use { source ->
                FileChannel.open(spare, CREATE_NEW, WRITE).use { cloneContent(source, it) }
            }
        } finally {
            Files.deleteIfExists(spare)
        }
    }

    /** Overwrites in place, which keeps the inode and with it hard links, attributes and ACLs. */
    private fun replaceContent(upload: Path, target: Entry) {
        FileChannel.open(upload, READ).use { source ->
            FileChannel.open(target.path, WRITE, NOFOLLOW_LINKS).use { it.truncate(cloneContent(source, it)) }
        }
        ensureNewer(target.path, target.modified) // the kernel clock is coarse, so two quick writes can tie
    }

    /** Returns the size. Uses copy_file_range, which ZFS turns into a block clone. */
    private fun cloneContent(source: FileChannel, sink: FileChannel): Long {
        val size = source.size()
        var position = 0L
        while (position < size) {
            val count = source.transferTo(position, size - position, sink.position(position))
            if (count == 0L) break // another program has just truncated the source
            position += count
        }
        return position
    }

    /** Stops the modification time at a URL going backwards, or staying the same, when its content changes. */
    private fun ensureNewer(path: Path, replaced: FileTime) {
        val previous = replaced.toInstant()
        if (Files.getLastModifiedTime(path, NOFOLLOW_LINKS).toInstant() <= previous) {
            try {
                Files.setLastModifiedTime(path, FileTime.from(previous.plusNanos(1000)))
            } catch (_: FileSystemException) {
                // Only the file's owner may do this. The content is already written, so carry on.
            }
        }
    }

    override suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String>,
        update: (Resource) -> Map<QName, Element>,
    ): Unit = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        change(entry) {
            val current = statExisting(entry.path)
            if (!current.isSameFile(entry)) throw StoreException(Reason.NotFound)
            properties(readAttributes(current.path)) // fails if they are damaged, rather than overwriting them
            val updated = update(resource(current))
            requireToken(current, lockTokens)
            writeProperties(current.path, updated)
        }
    }

    override suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
    ): Unit = io {
        if (path.isRoot) throw StoreException(Reason.AlreadyExists)
        val target = newMember(path)
        val parent = statExisting(target.parent)
        change(parent) {
            requireToken(parent, lockTokens)
            if (properties.isEmpty()) Files.createDirectory(target) else createWithProperties(target, properties)
        }
    }

    /** Renames a hidden directory into place, so that nobody sees it without its properties. */
    private fun createWithProperties(target: Path, properties: Map<QName, Element>) {
        // A rename would replace an empty directory.
        if (Files.exists(target, NOFOLLOW_LINKS)) throw StoreException(Reason.AlreadyExists)
        val directory = temporarySibling(target)
        try {
            Files.createDirectory(directory)
            writeProperties(directory, properties)
            Files.move(directory, target, ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(directory)
        }
    }

    override suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String>,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = io {
        val source = resolve(from) ?: throw StoreException(Reason.NotFound)
        val target = transferTarget(from, to)
        val existing = stat(target)
        if (existing?.isSameFile(source) == true) throw StoreException(Reason.Forbidden)
        // Checked again when the copy is complete. Checking now saves a pointless copy.
        check(resource(source), existing?.let { resource(it) })
        requireToken(existing ?: statExisting(target.parent), lockTokens)

        // A hidden copy, so that nobody sees half of it. Copying a collection into itself skips it.
        val copy = temporarySibling(target)
        try {
            val failures = mutableListOf<ResourceFailure>()
            copyTree(source, from, copy, to, recurse, failures)
            val result = rename(copy, target, to, lockTokens, isMove = false) { _, replaced ->
                check(resource(statExisting(source.path)), replaced?.let { resource(it) })
            }
            if (result.failures.isEmpty()) TransferResult(result.created, failures, result.resource) else result
        } finally {
            discard(copy)
        }
    }

    /** Members that cannot be copied are reported. Throws if [source] itself cannot be. */
    private fun copyTree(
        source: Entry,
        from: ResourcePath,
        target: Path,
        to: ResourcePath,
        recurse: Boolean,
        failures: MutableList<ResourceFailure>,
    ) {
        if (!source.isDirectory) return copyFile(source, target)
        val members = if (recurse) membersOf(source) else emptyList()
        Files.createDirectory(target)
        copyAttributes(source.path, target)
        for (member in members) {
            val copy = target.resolve(member.name)
            val reason = try {
                copyTree(member, from / member.name, copy, to / member.name, true, failures)
                continue
            } catch (e: StoreException) {
                e.reason
            } catch (e: IOException) {
                reasonFor(e)
            }
            discard(copy)
            val path = (if (reason in destinationFaults) to else from) / member.name
            failures += ResourceFailure(path, member.isDirectory, StoreException(reason))
        }
    }

    private fun copyFile(source: Entry, target: Path) = lock(source) {
        FileChannel.open(source.path, READ, NOFOLLOW_LINKS).use { input ->
            FileChannel.open(target, CREATE_NEW, WRITE).use { cloneContent(input, it) }
        }
        copyAttributes(source.path, target)
    }

    private fun copyAttributes(source: Path, target: Path) {
        val from = attributeView(source)
        val to = attributeView(target)
        for (name in from.list()) if (name != LOCKS) to.write(name, ByteBuffer.wrap(from.readBytes(name)))
    }

    private fun discard(temporary: Path) {
        stat(temporary)?.let { deleteTree(it, ResourcePath(emptyList()), it.device, emptySet(), mutableListOf()) }
    }

    override suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String>,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = io {
        val source = resolve(from) ?: throw StoreException(Reason.NotFound)
        if (to.isWithin(from)) throw StoreException(Reason.Forbidden)
        rename(source.path, transferTarget(from, to), to, lockTokens, isMove = true) { current, replaced ->
            check(resource(current), replaced?.let { resource(it) })
        }
    }

    /** The file system path for the destination of a copy or move. */
    private fun transferTarget(from: ResourcePath, to: ResourcePath): Path {
        if (from.isWithin(to)) throw StoreException(Reason.Forbidden) // replacing it would delete the source
        return newMember(to)
    }

    /**
     * Replaces [target] with [source]. A file replaces a file atomically. Otherwise what is there is
     * deleted first, and if that fails nothing is renamed. Unless this [isMove], [source] is a new copy.
     */
    private fun rename(
        source: Path,
        target: Path,
        path: ResourcePath,
        lockTokens: Set<String>,
        isMove: Boolean,
        check: (source: Entry, replaced: Entry?) -> Unit,
    ): TransferResult = lockForRename(source, target) { rename ->
        val replaced = rename.replaced
        check(rename.source, replaced)
        requirePossible(rename, target)
        val lockedMembers = if (isMove) locksWithin(rename.source) else emptyList()
        val failures = lockFailures(rename, lockedMembers, lockTokens, isMove).toMutableList()
        val keptLocks = replaced?.let { directLocks(it) }.orEmpty().filter { it.root == path }
        if (replaced != null && !rename.replacesFile && failures.isEmpty()) {
            deleteTree(replaced, path, rename.parent.device, lockTokens, failures)
        }
        if (failures.isEmpty()) {
            // Locks count only at their own root, so these take effect as part of the rename.
            if (keptLocks.isNotEmpty()) writeLocks(source, directLocks(rename.source) + keptLocks)
            Files.move(source, target, ATOMIC_MOVE)
            if (replaced != null && rename.replacesFile) ensureNewer(target, replaced.modified)
            // The source's own locks have stopped counting, but must not come back if it is moved back.
            if (isMove) removeLocks(source, target, lockedMembers.map { it.first }, keptLocks)
        }
        TransferResult(replaced == null, failures, if (failures.isEmpty()) resource(statExisting(target)) else null)
    }

    /** Fails if the source or destination needs a lock token. Returns any members that need one. */
    private fun lockFailures(
        rename: Rename,
        lockedMembers: List<Pair<Entry, List<Lock>>>,
        lockTokens: Set<String>,
        isMove: Boolean,
    ): List<ResourceFailure> {
        if (isMove) {
            requireToken(rename.source, lockTokens)
            requireToken(statExisting(rename.source.path.parent), lockTokens)
        }
        rename.replaced?.let { requireToken(it, lockTokens) }
        // Copying over a file changes the file, not the collection that it is in.
        if (isMove || !rename.replacesFile) requireToken(rename.parent, lockTokens)
        return (lockedMembers + rename.replaced?.let { locksWithin(it) }.orEmpty())
            .filter { (_, locks) -> locks.none { it.isUsable(lockTokens) } }
            .map { (entry, locks) ->
                ResourceFailure(pathOf(entry), entry.isDirectory, LockedException(locks.first(), isConflict = false))
            }
    }

    private fun removeLocks(source: Path, target: Path, members: List<Entry>, kept: List<Lock>) {
        try {
            writeLocks(target, kept)
            for (member in members) writeLocks(target.resolve(source.relativize(member.path)), emptyList())
        } catch (_: FileSystemException) {
            // The move is already done, and these locks no longer count.
        }
    }

    /** Finds likely failures before anything is deleted to make way for the source. */
    private fun requirePossible(rename: Rename, target: Path) {
        val source = rename.source
        val isForbidden = when (val replaced = rename.replaced) {
            null -> Files.exists(target, NOFOLLOW_LINKS) // a symlink or special file
            else -> replaced.isSameFile(source) // two hard links to one file, which a rename would leave alone
        }
        val isStuck = listOfNotNull(source, rename.replaced).any { isStuck(it) }
        if (isForbidden || isStuck || !isWritable(source.path.parent)) throw StoreException(Reason.Forbidden)
        if (source.device != rename.parent.device) throw StoreException(Reason.DifferentDataset)
        if (source.isDirectory && (!isWritable(source.path) || containsMount(source.path))) {
            throw StoreException(Reason.Forbidden)
        }
    }

    /** Whether members can be added to [directory]. */
    private fun isWritable(directory: Path): Boolean {
        if (systemUser == null) return Files.isWritable(directory)
        // Java can only ask this about the user that runs the process, so try it.
        val probe = temporaryMember(directory)
        return try {
            Files.createFile(probe)
            Files.delete(probe)
            true
        } catch (_: AccessDeniedException) {
            false
        }
    }

    /** Whether [entry] is in a directory like `/tmp`, where users can move and delete only what is their own. */
    private fun isStuck(entry: Entry): Boolean {
        val directory = entry.path.parent
        val mode = Files.getAttribute(directory, "unix:mode", NOFOLLOW_LINKS) as Int
        val user = systemUser?.id ?: ownerOf(Path.of("/proc/self/"))
        return mode and STICKY != 0 && user != 0 && user != ownerOf(directory) && user != ownerOf(entry.path)
    }

    private fun ownerOf(path: Path) = Files.getAttribute(path, "unix:uid") as Int

    /** Whether a dataset is mounted beneath [directory]. A rename would move it only until it is next mounted. */
    private fun containsMount(directory: Path): Boolean =
        Files.readAllLines(Path.of("/proc/self/mountinfo")).any { line ->
            val mountPoint = line.split(' ')[4].replace(octalEscape) { it.groupValues[1].toInt(8).toChar().toString() }
            mountPoint.startsWith("$directory/")
        }

    /** The current state of everything that a rename affects. */
    private class Rename(val source: Entry, val replaced: Entry?, val parent: Entry) {
        val entries = listOfNotNull(source, replaced, parent)
        val replacesFile = replaced != null && !replaced.isDirectory && !source.isDirectory

        fun hasSameFiles(other: Rename) =
            entries.size == other.entries.size && entries.zip(other.entries).all { (a, b) -> a.isSameFile(b) }
    }

    private fun statForRename(source: Path, target: Path) =
        Rename(statExisting(source), stat(target), statExisting(target.parent))

    private inline fun <T> lockForRename(source: Path, target: Path, block: (Rename) -> T): T {
        while (true) {
            val found = statForRename(source, target)
            change(found.entries) {
                val locked = statForRename(source, target)
                if (locked.hasSameFiles(found)) return block(locked)
            }
        }
    }

    override suspend fun delete(
        path: ResourcePath,
        lockTokens: Set<String>,
        check: (Resource?) -> Unit,
    ): List<ResourceFailure> = io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        val failures = mutableListOf<ResourceFailure>()
        change(entry) {
            val current = statExisting(entry.path)
            check(resource(current))
            val parent = statExisting(entry.path.parent)
            requireToken(current, lockTokens)
            requireToken(parent, lockTokens)
            deleteTree(current, path, parent.device, lockTokens, failures)
        }
        failures
    }

    /** Returns whether [entry] is gone. A directory is kept if anything in it could not be deleted. */
    private fun deleteTree(
        entry: Entry,
        path: ResourcePath,
        device: Long,
        lockTokens: Set<String>,
        failures: MutableList<ResourceFailure>,
    ): Boolean = try {
        // Never empty a dataset that is mounted inside this one: its mount point cannot be removed.
        if (entry.device != device) throw StoreException(Reason.Forbidden)
        requireToken(directLocks(entry), lockTokens)
        val empty = !entry.isDirectory || deleteMembers(entry, path, lockTokens, failures)
        if (empty) Files.deleteIfExists(entry.path)
        empty
    } catch (e: IOException) {
        failures += ResourceFailure(path, entry.isDirectory, StoreException(reasonFor(e), e))
        false
    } catch (e: StoreException) {
        failures += ResourceFailure(path, entry.isDirectory, e)
        false
    }

    /** Returns whether everything in [directory] is gone. A failure does not stop the rest being deleted. */
    private fun deleteMembers(
        directory: Entry,
        path: ResourcePath,
        lockTokens: Set<String>,
        failures: MutableList<ResourceFailure>,
    ): Boolean =
        Files.newDirectoryStream(directory.path).use { it.toList() }
            .filter { it.fileName.toString() != SNAPSHOT_DIRECTORY } // removing entries in here destroys snapshots
            .map { child ->
                val entry = stat(child)
                if (entry == null) {
                    Files.deleteIfExists(child) // a symlink or special file
                    true
                } else {
                    deleteTree(entry, path / child.fileName.toString(), directory.device, lockTokens, failures)
                }
            }
            .all { it }

    override suspend fun lock(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String>,
        check: (Resource?) -> Unit,
    ): LockResult = io {
        changes.write {
            val existing = resolve(path)
            check(existing?.let { resource(it) })
            if (existing == null) lockNew(path, request, lockTokens) else lockExisting(existing, path, request)
        }
    }

    private fun lockExisting(entry: Entry, path: ResourcePath, request: LockRequest): LockResult {
        val direct = directLocks(entry)
        val beneath = if (request.isInfinite) locksWithin(entry).flatMap { it.second } else emptyList()
        requireCompatible(request, direct + inheritedLocks(entry) + beneath)
        val lock = newLock(path, entry.isDirectory, request)
        writeLocks(entry.path, direct + lock)
        return LockResult(false, lock, resource(entry))
    }

    private fun lockNew(path: ResourcePath, request: LockRequest, lockTokens: Set<String>): LockResult {
        val target = newMember(path)
        val parent = statExisting(target.parent)
        requireCompatible(request, locksOn(parent).filter { it.isInfinite })
        requireToken(parent, lockTokens)
        if (Files.exists(target, NOFOLLOW_LINKS)) throw StoreException(Reason.Forbidden) // a symlink or special file
        val lock = newLock(path, false, request)
        // Linked into place once it is locked, so that nobody else can get at it first.
        val file = temporarySibling(target)
        try {
            Files.createFile(file)
            writeLocks(file, listOf(lock))
            Files.createLink(target, file)
        } finally {
            Files.deleteIfExists(file)
        }
        return LockResult(true, lock, resource(statExisting(target)))
    }

    private fun newLock(path: ResourcePath, isCollection: Boolean, request: LockRequest) = Lock(
        token = "urn:uuid:${UUID.randomUUID()}",
        root = path,
        isRootCollection = isCollection,
        isExclusive = request.isExclusive,
        isInfinite = request.isInfinite,
        owner = request.owner,
        creator = user,
        expires = clock.instant() + request.timeout,
        remaining = request.timeout,
    )

    private fun requireCompatible(request: LockRequest, locks: List<Lock>) {
        val conflict = locks.firstOrNull { it.isExclusive || request.isExclusive } ?: return
        throw LockedException(conflict, isConflict = true)
    }

    override suspend fun refreshLock(path: ResourcePath, token: String, timeout: Duration): Boolean =
        updateLock(path, token) { it.until(clock.instant() + timeout, timeout) }

    override suspend fun unlock(path: ResourcePath, token: String): Boolean = updateLock(path, token) { null }

    /** Replaces the lock with the result of [update], or removes it if that is null. */
    private suspend fun updateLock(path: ResourcePath, token: String, update: (Lock) -> Lock?): Boolean = io {
        changes.write {
            val lock = resolve(path)?.let { locksOn(it) }.orEmpty().find { it.token == token }
            if (lock != null && lock.creator != user) throw StoreException(Reason.Forbidden)
            val root = lock?.let { resolve(it.root) }
            if (root != null) {
                writeLocks(root.path, directLocks(root).mapNotNull { if (it.token == token) update(it) else it })
            }
            root != null
        }
    }

    /** Fails unless [tokens] include one for a lock that covers [entry], if there are any. */
    private fun requireToken(entry: Entry, tokens: Set<String>) = requireToken(locksOn(entry), tokens)

    private fun requireToken(locks: List<Lock>, tokens: Set<String>) {
        if (locks.isNotEmpty() && locks.none { it.isUsable(tokens) }) {
            throw LockedException(locks.first(), isConflict = false)
        }
    }

    /** Only the creator of a lock can use its token (RFC 4918 section 6.4). */
    private fun Lock.isUsable(tokens: Set<String>) = token in tokens && creator == user

    /** Every lock that covers [entry]. */
    private fun locksOn(entry: Entry): List<Lock> = directLocks(entry) + inheritedLocks(entry)

    private fun inheritedLocks(entry: Entry): List<Lock> =
        generateSequence(entry.path.parent) { it.parent }
            .takeWhile { it.startsWith(root) }
            .mapNotNull { stat(it) }
            .flatMap { directLocks(it) }
            .filter { it.isInfinite }
            .toList()

    /** The members of [directory], at any depth, that have locks of their own, even if the user cannot see them. */
    private fun locksWithin(directory: Entry): List<Pair<Entry, List<Lock>>> = asServer {
        val found = mutableListOf<Pair<Entry, List<Lock>>>()
        val pending = ArrayDeque(listOf(directory).filter { it.isDirectory })
        while (pending.isNotEmpty()) {
            val members = try {
                membersOf(pending.removeLast())
            } catch (_: FileSystemException) {
                continue // unreadable, or just deleted
            }
            for (member in members) {
                val locks = directLocks(member)
                if (locks.isNotEmpty()) found += member to locks
                if (member.isDirectory) pending += member
            }
        }
        found
    }

    /**
     * The locks taken out on [entry] itself. A lock counts only while its root still leads to the same
     * file, so one that was copied or renamed by another program is ignored.
     */
    private fun directLocks(entry: Entry, attributes: Map<String, ByteArray> = attributesOf(entry)): List<Lock> {
        val content = attributes[LOCKS] ?: return emptyList()
        // If the attribute is damaged there is no telling who held the locks, so let the file be used again.
        return runCatching { parseLockAttribute(content, entry.isDirectory, clock.instant()) }.getOrDefault(emptyList())
            .filter { it.root == pathOf(entry) || resolve(it.root)?.isSameFile(entry) == true }
    }

    private fun writeLocks(path: Path, locks: List<Lock>) {
        val content = if (locks.isEmpty()) null else lockAttribute(locks)
        if (content != null && !isReadable(content)) throw StoreException(Reason.InsufficientStorage)
        attributeView(path).replace(LOCKS, content)
    }

    /** An owner that is nested too deeply to be read back would take every lock on the resource with it. */
    private fun isReadable(locks: ByteArray) =
        locks.size <= MAX_LOCKS_SIZE && runCatching { parseDocument(locks) }.isSuccess

    private fun pathOf(entry: Entry) =
        ResourcePath(if (entry.path == root) emptyList() else root.relativize(entry.path).map { it.toString() })

    private class Entry(
        val path: Path,
        val isDirectory: Boolean,
        val device: Long,
        val inode: Long,
        val size: Long,
        val modified: FileTime,
        val created: FileTime,
    ) {
        val name: String get() = path.fileName.toString()

        fun isSameFile(other: Entry) = inode == other.inode && device == other.device
    }

    /** Null if there is nothing at [path], or if it is a symlink or special file. */
    private fun stat(path: Path): Entry? {
        val attributes: Map<String, Any?> = try {
            Files.readAttributes(path, ATTRIBUTES, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        val isDirectory = attributes["isDirectory"] as Boolean
        if (!isDirectory && attributes["isRegularFile"] != true) return null
        return Entry(
            path,
            isDirectory,
            attributes["dev"] as Long,
            attributes["ino"] as Long,
            attributes["size"] as Long,
            attributes["lastModifiedTime"] as FileTime,
            attributes["creationTime"] as FileTime,
        )
    }

    private fun statExisting(path: Path): Entry = stat(path) ?: throw StoreException(Reason.NotFound)

    /** Resolves one segment at a time, because the kernel would follow symlinks in parent directories. */
    private fun resolve(path: ResourcePath): Entry? {
        var entry = stat(root) ?: return null
        for (name in path.segments) {
            if (!entry.isDirectory || isReserved(name)) return null
            entry = stat(entry.path.resolve(name)) ?: return null
        }
        return entry
    }

    /** The file system path for a resource that may not exist yet, in a collection that must. */
    private fun newMember(path: ResourcePath): Path {
        if (path.isRoot) throw StoreException(Reason.IsCollection)
        val parent = resolve(path.parent)
        if (parent == null || !parent.isDirectory) throw StoreException(Reason.ParentNotFound)
        if (isReserved(path.name)) throw StoreException(Reason.Forbidden)
        return parent.path.resolve(path.name)
    }

    /** In the target's own directory, so that it inherits the right default ACL and can be linked. */
    private fun temporarySibling(target: Path): Path = temporaryMember(target.parent)

    private fun temporaryMember(directory: Path): Path = directory.resolve(UPLOAD_PREFIX + UUID.randomUUID())

    private fun attributesOf(entry: Entry): Map<String, ByteArray> = try {
        readAttributes(entry.path)
    } catch (_: FileSystemException) {
        // Unreadable, or just deleted. The resource itself can still be listed, but its locks always count.
        try {
            asServer { readAttributes(entry.path).filterKeys { it == LOCKS } }
        } catch (_: FileSystemException) {
            emptyMap()
        }
    }

    private fun resource(entry: Entry, inheritedLocks: List<Lock> = inheritedLocks(entry)): Resource {
        val attributes = attributesOf(entry)
        val modified = entry.modified.toInstant()
        return Resource(
            isCollection = entry.isDirectory,
            created = entry.created.toInstant(),
            modified = modified,
            length = if (entry.isDirectory) 0 else entry.size,
            etag = if (entry.isDirectory) null else
                "\"%x-%x-%x.%x\"".format(entry.inode, entry.size, modified.epochSecond, modified.nano),
            contentType = attributes[CONTENT_TYPE]?.decodeToString(),
            locks = directLocks(entry, attributes) + inheritedLocks,
            // One damaged attribute must not make a whole collection unlistable.
            properties = lazy { runCatching { properties(attributes) }.getOrDefault(emptyMap()) },
            quota = lazy { if (entry.isDirectory) asUser { quota(entry.path) } else null },
        )
    }

    /** The same figures as `df`, or null if [directory] has just been deleted. */
    private fun quota(directory: Path): Quota? = try {
        val store = Files.getFileStore(directory)
        // Read separately, so a change in between can make the difference slightly wrong.
        Quota(store.usableSpace, (store.totalSpace - store.unallocatedSpace).coerceAtLeast(0))
    } catch (_: IOException) {
        null
    }

    private fun attributeView(path: Path) =
        Files.getFileAttributeView(path, UserDefinedFileAttributeView::class.java, NOFOLLOW_LINKS)

    private fun UserDefinedFileAttributeView.readBytes(name: String): ByteArray {
        val buffer = ByteBuffer.allocate(size(name))
        read(name, buffer)
        return buffer.array().copyOf(buffer.position())
    }

    private fun UserDefinedFileAttributeView.replace(name: String, value: ByteArray?) {
        if (value != null) write(name, ByteBuffer.wrap(value)) else if (name in list()) delete(name)
    }

    private fun readAttributes(path: Path): Map<String, ByteArray> {
        val view = attributeView(path)
        return view.list().filter { it in ATTRIBUTES_READ }.associateWith { view.readBytes(it) }
    }

    private fun writeAttributes(path: Path, upload: Upload) {
        upload.contentType?.let { attributeView(path).replace(CONTENT_TYPE, it.toByteArray()) }
        if (upload.properties.isNotEmpty()) {
            writeProperties(path, properties(readAttributes(path)) + upload.properties)
        }
    }

    /** The properties held in [attributes]. Fails if they are damaged. */
    private fun properties(attributes: Map<String, ByteArray>): Map<QName, Element> {
        val document = try {
            attributes[PROPERTIES]?.let { parseDocument(it) }
        } catch (e: SAXException) {
            throw IllegalStateException("The properties stored in user.$PROPERTIES are damaged", e)
        }
        val language = language(attributes)?.let { davElement(CONTENT_LANGUAGE, it) }
        return (document?.childElements.orEmpty() + listOfNotNull(language)).associateBy { it.qName }
    }

    /** Null if another program has stored something that cannot be a Content-Language header. */
    private fun language(attributes: Map<String, ByteArray>): String? =
        attributes[LANGUAGE]?.decodeToString()?.trim()?.takeIf { isContentLanguage(it) }

    /**
     * Most properties share one attribute, because replacing a single small attribute is atomic. The
     * language has a standard attribute of its own, so a crash can separate it from the rest. A failure cannot.
     */
    private fun writeProperties(path: Path, properties: Map<QName, Element>) {
        val view = attributeView(path)
        val previous = readAttributes(path)
        view.replace(PROPERTIES, document(properties - CONTENT_LANGUAGE))
        val language = properties[CONTENT_LANGUAGE]?.textContent?.trim()
        if (language == language(previous)) return
        try {
            view.replace(LANGUAGE, language?.toByteArray())
        } catch (e: IOException) {
            view.replace(PROPERTIES, previous[PROPERTIES])
            throw e
        }
    }

    private fun document(properties: Map<QName, Element>): ByteArray? {
        if (properties.isEmpty()) return null
        val document = buildString {
            XmlWriter(this).document("prop") { properties.values.forEach { copy(it) } }
        }.toByteArray()
        if (document.size > MAX_ATOMIC_ATTRIBUTE_SIZE) throw StoreException(Reason.InsufficientStorage)
        return document
    }

    /** Runs a change to [entry] with other changes to it, and to WebDAV locks, held off. */
    private inline fun <T> change(entry: Entry, block: () -> T): T = change(listOf(entry), block)

    private inline fun <T> change(entries: List<Entry>, block: () -> T): T = changes.read { lock(entries, block) }

    private inline fun <T> lock(entry: Entry, block: () -> T): T = lock(listOf(entry), block)

    /** Never call this with a lock already held: always taking them in the same order prevents deadlock. */
    private inline fun <T> lock(entries: List<Entry>, block: () -> T): T {
        val stripes = entries.map { (it.inode xor it.device).hashCode().mod(mutexes.size) }.distinct().sorted()
        stripes.forEach { mutexes[it].lock() }
        try {
            return block()
        } finally {
            stripes.forEach { mutexes[it].unlock() }
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(dispatcher) { translate { asUser(block) } }

    /** Runs [block], which must stay on this thread, with the user's own file permissions. */
    private fun <T> asUser(block: () -> T): T = if (systemUser == null) block() else ThreadUser.run(systemUser, block)

    /** Runs [block] with the file permissions of the server instead. */
    private fun <T> asServer(block: () -> T): T =
        if (systemUser == null) block() else ThreadUser.run(SystemUser.process, block)

    private inline fun <T> translate(block: () -> T): T = try {
        block()
    } catch (e: FileSystemException) {
        throw StoreException(reasonFor(e), e)
    } catch (e: IOException) {
        // Channels report a full disk as a plain IOException. Anything else is not ours to interpret.
        val reason = reasonFor(e)
        if (reason != Reason.DiskFull && reason != Reason.QuotaExceeded) throw e
        throw StoreException(reason, e)
    }

    private fun reasonFor(e: IOException): Reason = when {
        e is NoSuchFileException -> Reason.NotFound
        e is FileAlreadyExistsException -> Reason.AlreadyExists
        e is AccessDeniedException -> Reason.Forbidden
        SystemError.QuotaExceeded.isCauseOf(e) -> Reason.QuotaExceeded
        SystemError.NoSpaceLeft.isCauseOf(e) -> Reason.DiskFull
        SystemError.ArgumentListTooLong.isCauseOf(e) -> Reason.InsufficientStorage // an attribute over 64K
        SystemError.NameTooLong.isCauseOf(e) -> Reason.NameTooLong
        else -> Reason.Forbidden
    }

    private companion object {
        const val UPLOAD_PREFIX = RESERVED_PREFIX + "upload-"
        const val SNAPSHOT_DIRECTORY = ".zfs"

        /** The bit in a directory's mode that restricts deletion. */
        const val STICKY = 0x200
        const val ATTRIBUTES = "unix:isDirectory,isRegularFile,dev,ino,size,lastModifiedTime,creationTime"

        // Extended attributes, in Linux's "user." namespace. The first two are freedesktop.org conventions.
        const val CONTENT_TYPE = "mime_type"
        const val LANGUAGE = "xdg.language"
        const val PROPERTIES = "kdav.properties"
        const val LOCKS = "kdav.locks"
        val ATTRIBUTES_READ = setOf(CONTENT_TYPE, LANGUAGE, PROPERTIES, LOCKS)

        /** Near a quota, ZFS makes every write wait for the disk, so many small ones would take minutes. */
        const val WRITE_SIZE = 256 * 1024

        /** ZFS stores a bigger attribute as a hidden file, which it empties and then rewrites. */
        const val MAX_ATOMIC_ATTRIBUTE_SIZE = 32 * 1024

        /** Smaller, because it does the same if all of a file's attributes come to more than 64K. */
        const val MAX_LOCKS_SIZE = 16 * 1024

        /** Problems with where a copy is going, not with what is being copied. */
        val destinationFaults =
            setOf(Reason.QuotaExceeded, Reason.DiskFull, Reason.InsufficientStorage, Reason.NameTooLong)

        val octalEscape = Regex("""\\(\d{3})""")

        fun isReserved(name: String) = name == SNAPSHOT_DIRECTORY || name.startsWith(RESERVED_PREFIX)
    }
}
