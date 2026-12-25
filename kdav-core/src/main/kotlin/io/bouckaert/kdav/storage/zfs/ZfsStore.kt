package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.CONTENT_LANGUAGE
import io.bouckaert.kdav.User
import io.bouckaert.kdav.XmlWriter
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davElement
import io.bouckaert.kdav.isContentLanguage
import io.bouckaert.kdav.parseDocument
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Change
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.FoundRedirect
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.LockResult
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.Permissions
import io.bouckaert.kdav.storage.Placement
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Quota
import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Sync
import io.bouckaert.kdav.storage.SyncResult
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.TransferResult
import io.bouckaert.kdav.storage.Version
import io.bouckaert.kdav.storage.Versions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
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
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.xml.namespace.QName
import kotlin.concurrent.read
import kotlin.concurrent.withLock
import kotlin.concurrent.write
import kotlin.random.Random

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
    /** Held while a binding is recorded. Nothing else is locked while it is, so it cannot cause a deadlock. */
    private val recording: ReentrantLock,
    /** The name of the user that this acts for. */
    private val user: String?,
    /** The Linux user to act as, unless that is the one that runs this process. */
    private val systemUser: SystemUser?,
    private val snapshots: Snapshots,
    private val storedNames: StoredNames,
) : ResourceStore {
    public constructor(
        root: Path,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: InstantSource = InstantSource.system(),
    ) : this(root, dispatcher, clock, Snapshots())

    internal constructor(
        root: Path,
        dispatcher: CoroutineDispatcher,
        clock: InstantSource,
        snapshots: Snapshots,
    ) : this(
        root.toRealPath(),
        dispatcher,
        clock,
        mutexes = Array(64) { ReentrantLock() },
        changes = ReentrantReadWriteLock(),
        recording = ReentrantLock(),
        user = null,
        systemUser = null,
        snapshots,
        StoredNames(),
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
        return ZfsStore(root, dispatcher, clock, mutexes, changes, recording, user.name, other, snapshots, storedNames)
    }

    override suspend fun find(path: ResourcePath): Resource? = io { resolve(path)?.let { resource(it) } }

    override suspend fun findRedirect(path: ResourcePath): FoundRedirect? = io {
        try {
            val file = firstFile(path)
            val redirect = file?.let { redirect(it) { attributesOf(it) } }
            redirect?.let { FoundRedirect(pathOf(file), it) }
        } catch (_: FileSystemException) {
            null // whatever is wrong with the path, there is nothing there that the user can reach
        }
    }

    /** The first thing on the way to [path] that is not a directory. */
    private fun firstFile(path: ResourcePath): Entry? {
        var entry = stat(root) ?: return null
        for (name in path.segments) {
            entry = stat(placeOf(entry, name) ?: return null) ?: return null
            if (!entry.isDirectory) return entry
        }
        return null
    }

    /**
     * Whatever another program writes to a redirect's file has to be reachable, so the attribute counts only while
     * the file is empty.
     */
    private inline fun redirect(entry: Entry, attributes: () -> Map<String, ByteArray>): Redirect? =
        if (entry.isDirectory || entry.size > 0) null else attributes()[REDIRECT]?.let { parseRedirectAttribute(it) }

    override suspend fun createRedirect(
        path: ResourcePath,
        redirect: Redirect,
        lockTokens: Set<String>,
        position: Position?,
    ): Unit = io {
        val target = newMember(path)
        val parent = statExisting(target.parent)
        change(parent) {
            requireToken(parent, lockTokens)
            createEmpty(target, parent, position) { writeRedirect(it, redirect) }
        }
    }

    override suspend fun updateRedirect(
        path: ResourcePath,
        lockTokens: Set<String>,
        update: (Resource) -> Redirect,
    ): Unit = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        change(entry) {
            val current = statExisting(entry.path)
            if (!current.isSameFile(entry)) throw StoreException(Reason.NotFound)
            val updated = update(resource(current))
            requireToken(current, lockTokens)
            writeRedirect(current.path, updated)
        }
    }

    private fun writeRedirect(path: Path, redirect: Redirect) {
        val content = redirectAttribute(redirect)
        if (content.size > MAX_REDIRECT_SIZE) throw StoreException(Reason.InsufficientStorage)
        replaceAttribute(path, REDIRECT, content)
    }

    /** Creates an empty file at [target], which nobody else can get at until [prepare] is done with it. */
    private fun createEmpty(target: Path, parent: Entry, position: Position?, prepare: (Path) -> Unit) {
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            throw StoreException(if (stat(target) == null) Reason.NameNotAllowed else Reason.AlreadyExists)
        }
        val file = temporarySibling(target)
        try {
            Files.createFile(file)
            prepare(file)
            placing(parent, target, statExisting(file), position) { Files.createLink(target, file) }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    override suspend fun members(path: ResourcePath): List<Member> = io {
        val directory = resolve(path) ?: throw StoreException(Reason.NotFound)
        val inherited = locksOn(directory).filter { it.isInfinite }
        membersInOrder(directory).map { Member(it.name, resource(it, inherited)) }
    }

    private fun membersInOrder(directory: Entry): List<Entry> {
        val members = membersOf(directory)
        val order = order(attributesOf(directory))
        return if (order == null) members else members.sortedBy(order)
    }

    /** Null if the members of the collection with these [attributes] are in no particular order. */
    private fun order(attributes: Map<String, ByteArray>): RecordedOrder? =
        attributes[ORDER]?.let { parseOrderAttribute(it) }

    /** Anything that is not in the [order], such as what another program has added, comes last, oldest first. */
    private fun List<Entry>.sortedBy(order: RecordedOrder): List<Entry> {
        val rest = associateByTo(HashMap()) { it.name }
        return order.names().mapNotNull { rest.remove(it) } +
            rest.values.sortedWith(compareBy({ it.created }, { it.name }))
    }

    /** The [names] of a collection's members in the order they are to have, and when each member was created. */
    private class NewOrder(val type: String, val names: List<String>, private val created: Map<String, FileTime>) {
        /** Fails if there is not enough room for the names. */
        fun attribute(): ByteArray = orderAttribute(type, names).takeIf { it.size <= MAX_ORDER_SIZE }
            ?: orderAttribute(type, names.dropLast(countInOrderAnyway())).takeIf { it.size <= MAX_ORDER_SIZE }
            ?: throw StoreException(Reason.InsufficientStorage)

        /** How many members at the end need not be recorded, because without that they come last, oldest first. */
        private fun countInOrderAnyway(): Int {
            val byAge = compareBy<String>({ created[it] }, { it })
            return names.asReversed().zipWithNext().takeWhile { (later, earlier) -> byAge.compare(earlier, later) < 0 }
                .size + 1
        }
    }

    /**
     * The order after [member] has become the one at [target], in [parent]. If it was there before under another
     * name, that is [renamed]. Null if the members are in no particular order.
     */
    private fun newOrder(
        parent: Entry,
        target: Path,
        member: Entry?,
        position: Position?,
        renamed: String? = null,
    ): NewOrder? {
        val order = order(attributesOf(parent))
            ?: if (position == null) return null else throw StoreException(Reason.NotOrdered)
        val members = membersOf(parent).sortedBy(order)
        val names = MemberOrder(members.map { it.name })
        val name = target.fileName.toString()
        if (renamed != null) names.rename(renamed, name)
        val place = position?.let { it.with(storedNames.of(parent)) } ?: Position.Last.takeIf { name !in names }
        if (place != null && !names.place(name, place)) throw StoreException(Reason.PositionNotFound)
        val created = members.associateTo(HashMap()) { it.name to it.created }
        if (member != null) created[name] = member.created
        return NewOrder(order.type, names.names, created)
    }

    /** The same position with the name in it as [storedName] gives it. */
    private fun Position.with(storedName: (String) -> String): Position = when (this) {
        Position.First, Position.Last -> this
        is Position.Before -> Position.Before(storedName(name))
        is Position.After -> Position.After(storedName(name))
    }

    /** Fails if [position] is not possible for what is to be at [target]. */
    private fun requirePlace(target: Path, position: Position?, lockTokens: Set<String>) {
        if (position == null) return
        val parent = statExisting(target.parent)
        newOrder(parent, target, null, position)
        requireToken(parent, lockTokens) // the order belongs to the collection
    }

    /**
     * Runs [add], which makes [member] the one at [target]. If its [parent] is ordered, it is first given its place:
     * if something goes wrong, a name in the order without a member does no harm, but the opposite would. The order is
     * put back if [add] fails, or if [isDone] says so.
     */
    private fun <T> placing(
        parent: Entry,
        target: Path,
        member: Entry,
        position: Position?,
        renamed: String? = null,
        isDone: (T) -> Boolean = { true },
        add: () -> T,
    ): T {
        val order = newOrder(parent, target, member, position, renamed) ?: return add()
        val previous = attributeView(parent.path).readBytes(ORDER)
        replaceAttribute(parent.path, ORDER, order.attribute())
        var isAdded = false
        try {
            return add().also { isAdded = isDone(it) }
        } finally {
            if (!isAdded) replaceAttribute(parent.path, ORDER, previous)
        }
    }

    /** Runs [update], which changes the content of [existing] but leaves it where it is, unless [position] is given. */
    private fun <T> updating(
        existing: Entry,
        position: Position?,
        isDone: (T) -> Boolean = { true },
        update: () -> T,
    ): T {
        if (position == null) return update()
        return placing(statExisting(existing.path.parent), existing.path, existing, position, null, isDone, update)
    }

    override suspend fun reorder(
        path: ResourcePath,
        placements: List<Placement>,
        lockTokens: Set<String>,
        orderingType: (Resource) -> String?,
    ): List<ResourceFailure> = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        if (!entry.isDirectory) throw StoreException(Reason.ParentNotFound)
        change(entry) {
            val current = statExisting(entry.path)
            if (!current.isSameFile(entry)) throw StoreException(Reason.NotFound)
            val type = orderingType(resource(current))
            requireToken(current, lockTokens)
            reorder(current, path, type, placements)
        }
    }

    private fun reorder(
        directory: Entry,
        path: ResourcePath,
        type: String?,
        requested: List<Placement>,
    ): List<ResourceFailure> {
        val storedName = storedNames.of(directory)
        val placements = requested.map { Placement(storedName(it.name), it.position.with(storedName)) }
        val members = membersInOrder(directory).associateBy { it.name }
        val order = MemberOrder(members.keys)
        fun failure(name: String, cause: StoreException) =
            ResourceFailure(path / name, members[name]?.isDirectory == true, cause)

        val failures = placements.mapNotNull { (name, position) ->
            val reason = when {
                type == null -> Reason.NotOrdered
                name !in order || !order.place(name, position) -> Reason.PositionNotFound
                else -> null
            }
            reason?.let { failure(name, StoreException(it)) }
        }
        if (failures.isNotEmpty()) return failures.distinctBy { it.path }

        val isNewType = type != order(attributesOf(directory))?.type
        val placed = if (isNewType) placements.mapTo(HashSet()) { it.name } else emptySet()
        val names = order.names.partition { it in placed }.let { (first, rest) -> first + rest }
        val problems = mutableListOf<ResourceFailure>()
        collect(problems, directory) {
            val newOrder = type?.let { NewOrder(it, names, members.mapValues { (_, member) -> member.created }) }
            replaceAttribute(directory.path, ORDER, newOrder?.attribute())
        }
        val cause = problems.singleOrNull()?.cause ?: return emptyList()
        return if (isNewType) problems else placements.map { it.name }.distinct().map { failure(it, cause) }
    }

    private fun membersOf(directory: Entry): List<Entry> =
        Files.newDirectoryStream(directory.path).use { it.toList() }
            .filterNot { isReserved(it.fileName.toString()) }
            .sorted()
            .mapNotNull { stat(it) }

    override suspend fun open(path: ResourcePath, version: String?): Content = io {
        if (version != null) {
            val source = readableVersion(path, version)
            val channel = FileChannel.open(source.entry.path, READ, NOFOLLOW_LINKS)
            return@io Content(source.resource, Channels.newInputStream(channel))
        }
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
        position: Position?,
        modified: Instant?,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult {
        val (target, isElsewhere) = io {
            val target = newMember(path)
            // Checked again when the upload is complete. Checking now saves a pointless upload.
            val existing = stat(target)
            requireToken(existing ?: statExisting(target.parent), lockTokens)
            requirePlace(target, position, lockTokens)
            target to (existing != null && !canChange(target.parent))
        }
        val file = if (isElsewhere) temporaryMember(temporaryDirectory) else temporarySibling(target)
        val upload = Upload(file, isElsewhere, contentType, properties, lockTokens, position, modified)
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
        val directory = io {
            val directory = resolve(collection) ?: throw StoreException(Reason.NotFound)
            if (!directory.isDirectory) throw StoreException(Reason.ParentNotFound)
            requireToken(directory, lockTokens)
            // Checked again when the upload is complete, with the name that the file gets.
            temporaryMember(directory.path).also { requirePlace(it, position, lockTokens) }
            directory
        }
        val file = temporaryMember(directory.path)
        val upload = Upload(file, false, contentType, properties, lockTokens, position, modified)
        return receive(upload, write) {
            names.firstNotNullOf { name ->
                val target = placeOf(directory, (collection / name).name)
                val isPossible = target != null && !Files.exists(target, NOFOLLOW_LINKS)
                val result = if (isPossible) create(upload, target) { check(resource(it)) } else null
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
                open(upload, CREATE_NEW, WRITE).use { file ->
                    val buffered = Channels.newOutputStream(file).buffered(WRITE_SIZE)
                    write(Channels.newChannel(buffered))
                    buffered.flush()
                }
                asUser(commit)
            } finally {
                if (upload.isElsewhere) asServer { Files.deleteIfExists(upload.path) }
                else asUser { Files.deleteIfExists(upload.path) }
            }
        }
    }

    private fun open(upload: Upload, vararg options: OpenOption): FileChannel =
        if (upload.isElsewhere) asServer { FileChannel.open(upload.path, options.toSet(), PRIVATE) }
        else asUser { FileChannel.open(upload.path, *options) }

    /**
     * An upload, the metadata to record with it, the lock tokens submitted with it, and where it goes. One that
     * [isElsewhere] is in the server's own temporary directory, because the user may change the file but not add
     * anything to the directory that it is in.
     */
    private class Upload(
        val path: Path,
        val isElsewhere: Boolean,
        val contentType: String?,
        val properties: Map<QName, Element>,
        val lockTokens: Set<String>,
        val position: Position?,
        val modified: Instant?,
    )

    private fun commit(upload: Upload, target: Path, check: (Resource?) -> Unit): PutResult {
        while (true) {
            val existing = stat(target)
            if (existing == null && upload.isElsewhere) throw StoreException(Reason.NotPermitted)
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
            upload.modified?.let { setModified(upload.path, it) }
            val isCreated = placing(parent, target, statExisting(upload.path), upload.position, isDone = { it }) {
                link(target, upload.path)
            }
            return if (isCreated) PutResult(true, resource(statExisting(target))) else null
        }
    }

    /** Makes [target] another path of [file]. Returns false if there is already a resource there. */
    private fun link(target: Path, file: Path): Boolean = try {
        Files.createLink(target, file) // unlike a rename, this fails if the target exists
        true
    } catch (e: FileAlreadyExistsException) {
        if (stat(target) == null) throw StoreException(Reason.Forbidden, e) // a symlink or special file
        false
    }

    /** Returns null if [existing] has just been deleted or replaced. */
    private fun overwrite(upload: Upload, existing: Entry, check: (Resource?) -> Unit): PutResult? {
        if (existing.isDirectory) throw StoreException(Reason.IsCollection)
        // Before holding up other changes, because it can take a while.
        open(upload, READ).use { requireRoom(it, existing) }
        val parent = if (upload.position == null) null else statExisting(existing.path.parent)
        return change(listOfNotNull(existing, parent)) {
            val current = stat(existing.path)
            if (current == null || !current.isSameFile(existing)) {
                null
            } else {
                check(resource(current))
                requireToken(current, upload.lockTokens)
                parent?.let { requireToken(it, upload.lockTokens) }
                updating(current, upload.position) {
                    replaceAttribute(current.path, REDIRECT, null)
                    writeAttributes(current.path, upload)
                    open(upload, READ).use { replaceContent(it, current) }
                    try {
                        // The client's time counts, even if it makes the file older (D-4918-4 in PLAN.md).
                        upload.modified?.let { setModified(current.path, it) }
                    } catch (_: FileSystemException) {
                        // Only the file's owner may do this. The content is already written, so carry on.
                    }
                }
                PutResult(false, resource(statExisting(current.path)))
            }
        }
    }

    /**
     * Fails if there is no room for a copy of [content] beside [target]. Running out while overwriting a file would
     * destroy the old content without storing the new, so if space is short, try with a spare file first.
     */
    private fun requireRoom(content: FileChannel, target: Entry) {
        // Half, because the space that the content itself takes may not be counted yet.
        if (Files.getFileStore(target.path).usableSpace / 2 > content.size()) return
        if (!canChange(target.path.parent)) throw StoreException(Reason.DiskFull) // nowhere to try
        val spare = temporarySibling(target.path)
        try {
            FileChannel.open(spare, CREATE_NEW, WRITE).use { cloneContent(content, it) }
        } finally {
            Files.deleteIfExists(spare)
        }
    }

    /** Overwrites in place, which keeps the inode and with it hard links, attributes and ACLs. */
    private fun replaceContent(content: FileChannel, target: Entry) {
        FileChannel.open(target.path, WRITE, NOFOLLOW_LINKS).use { it.truncate(cloneContent(content, it)) }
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

    /**
     * Sets the modification time to [time], in whole seconds because clients see no more than that. The rest is random:
     * entity tags, versions and sync need a different time for different content, and clients can send the same one.
     */
    private fun setModified(path: Path, time: Instant) {
        val fraction = Random.nextLong(1_000_000_000)
        Files.setLastModifiedTime(path, FileTime.from(time.truncatedTo(ChronoUnit.SECONDS).plusNanos(fraction)))
    }

    /**
     * Lets everybody who can read the [file] execute it, or nobody. If it is that way already, whoever can execute it
     * stays the same.
     */
    private fun setExecutable(file: Entry, isExecutable: Boolean) {
        if (file.isExecutable == isExecutable) return
        val acl = try {
            NativeCalls.attribute(file.path, ACL)?.let { PosixAcl.parse(it) }
        } catch (_: IllegalCallerException) {
            null // the application does not allow native calls
        }
        // Taking it away needs no more than the mode, because in an ACL that sets the mask.
        if (acl != null && isExecutable) writeAcl(file, acl.executable())
        else setMode(file.path, file.modeIf(isExecutable))
    }

    private fun setMode(path: Path, mode: Int) {
        Files.setAttribute(path, "unix:mode", mode)
    }

    override suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String>,
        modified: Instant?,
        isExecutable: Boolean?,
        update: (Resource) -> Map<QName, Element>,
    ): Unit = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        change(entry) {
            val current = statExisting(entry.path)
            if (!current.isSameFile(entry)) throw StoreException(Reason.NotFound)
            val attributes = readAnyway { readAttributes(current.path) }
            properties(attributes) // fails if they are damaged, rather than overwriting them
            val updated = update(resource(current, attributes = attributes))
            requireToken(current, lockTokens)
            // The content stays the same, and so does the entity tag if this is the time that the file has already.
            val time = modified?.takeIf { it.epochSecond != current.modified.to(TimeUnit.SECONDS) }
            time?.let { setModified(current.path, it) }
            isExecutable?.let { setExecutable(current, it) }
            try {
                writeProperties(current.path, updated)
            } catch (e: Exception) {
                if (time != null) Files.setLastModifiedTime(current.path, current.modified)
                if (isExecutable != null) setMode(current.path, current.mode)
                throw e
            }
        }
    }

    override suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        orderingType: String?,
        position: Position?,
    ): Unit = io {
        if (path.isRoot) throw StoreException(Reason.AlreadyExists)
        val target = newMember(path)
        val parent = statExisting(target.parent)
        change(parent) {
            requireToken(parent, lockTokens)
            val isPlain = properties.isEmpty() && orderingType == null && position == null
            if (isPlain && order(attributesOf(parent)) == null) {
                Files.createDirectory(target)
            } else {
                createDirectory(target, parent, position) {
                    writeProperties(it, properties)
                    if (orderingType != null) {
                        replaceAttribute(it, ORDER, NewOrder(orderingType, emptyList(), emptyMap()).attribute())
                    }
                }
            }
        }
    }

    /** Creates a directory at [target], which nobody else can see until [prepare] is done with it. */
    private fun createDirectory(target: Path, parent: Entry, position: Position?, prepare: (Path) -> Unit) {
        // A rename would replace an empty directory.
        if (Files.exists(target, NOFOLLOW_LINKS)) throw StoreException(Reason.AlreadyExists)
        val directory = temporarySibling(target)
        try {
            Files.createDirectory(directory)
            prepare(directory)
            placing(parent, target, statExisting(directory), position) { Files.move(directory, target, ATOMIC_MOVE) }
        } finally {
            Files.deleteIfExists(directory)
        }
    }

    override suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String>,
        position: Position?,
        version: String?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = io {
        val saved = version?.let { readableVersion(from, it) }
        val source = saved?.entry ?: resolve(from) ?: throw StoreException(Reason.NotFound)
        val checkSource = { current: Entry, destination: Resource? ->
            check(saved?.resource ?: resource(current), destination)
        }
        val target = if (saved == null) transferTarget(source, to) else newMember(to)
        val existing = stat(target)
        if (existing?.isSameFile(source) == true) throw StoreException(Reason.Forbidden)
        // Checked again when the copy is complete. Checking now saves a pointless copy.
        checkSource(source, existing?.let { resource(it) })
        requireTokenToCopy(source, existing, target, to, lockTokens)
        requirePlace(target, position, lockTokens)

        // Changing something does not need permission to add to the collection that it is in.
        val isInside = existing != null && existing.isDirectory == source.isDirectory && !canChange(target.parent)
        if (isInside && !source.isDirectory) return@io copyOver(source, existing, lockTokens, position, checkSource)
        // A hidden copy, so that nobody sees half of it. Copying a collection into itself skips it.
        val copy = if (isInside) temporaryMember(target) else temporarySibling(target)
        try {
            val failures = mutableListOf<ResourceFailure>()
            copyTree(source, from, copy, to, recurse, failures, copies = mutableMapOf())
            val result = apply(statExisting(copy), target, to, lockTokens, position) { replaced ->
                checkSource(statExisting(source.path), replaced?.let { resource(it) })
            }
            if (result.failures.isEmpty()) TransferResult(result.created, failures, result.resource)
            else TransferResult(result.created, result.failures.map { it.requestedAs(to, toPath(target)) })
        } finally {
            discard(copy)
        }
    }

    /** Copies the file [source] straight over [existing]. */
    private fun copyOver(
        source: Entry,
        existing: Entry,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Entry, destination: Resource?) -> Unit,
    ): TransferResult = change(listOf(source, existing)) {
        val current = stat(existing.path)?.takeIf { it.isSameFile(existing) }
            ?: throw StoreException(Reason.NotPermitted) // it has gone, and cannot be created again
        val currentSource = statExisting(source.path)
        if (!currentSource.isSameFile(source)) throw StoreException(Reason.NotFound)
        check(currentSource, resource(current))
        requireToken(current, lockTokens)
        updating(current, position) { overwrite(current, currentSource) }
        TransferResult(false, emptyList(), resource(statExisting(current.path)))
    }

    /** Members that cannot be copied are reported. Throws if [source] itself cannot be. */
    private fun copyTree(
        source: Entry,
        from: ResourcePath,
        target: Path,
        to: ResourcePath,
        recurse: Boolean,
        failures: MutableList<ResourceFailure>,
        copies: MutableMap<Pair<Long, Long>, Path>,
    ) {
        if (!source.isDirectory) return copyFile(source, target, copies)
        // In order, because the age of a member can decide its place.
        val members = if (recurse) membersInOrder(source) else emptyList()
        Files.createDirectory(target)
        copyAttributes(source.path, target)
        for (member in members) {
            val copy = target.resolve(member.name)
            val reason = try {
                copyTree(member, from / member.name, copy, to / member.name, true, failures, copies)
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

    /** A file with several paths in the source is copied once, and the copy has several too (RFC 5842 section 2.3). */
    private fun copyFile(source: Entry, target: Path, copies: MutableMap<Pair<Long, Long>, Path>) {
        val copy = if (source.isShared) copies[source.file] else null
        if (copy != null) {
            Files.createLink(target, copy)
            return
        }
        lock(source) {
            FileChannel.open(source.path, READ, NOFOLLOW_LINKS).use { input ->
                FileChannel.open(target, CREATE_NEW, WRITE).use { cloneContent(input, it) }
            }
            copyAttributes(source.path, target)
        }
        setExecutable(statExisting(target), source.isExecutable)
        if (source.isShared) copies[source.file] = target
    }

    private fun copyAttributes(source: Path, target: Path) {
        for ((name, value) in attributesToCopy(source)) replaceAttribute(target, name, value)
    }

    private fun attributesToCopy(source: Path, isWanted: (String) -> Boolean = ::isCopied): Map<String, ByteArray> =
        attributeView(source).readAll(isWanted)

    private fun isCopied(attribute: String) = attribute !in ATTRIBUTES_NOT_COPIED

    /** What has to happen for a copy to take effect at [parent]'s member. */
    private class Changes(val parent: Entry) {
        /** Copies, and what is already there of the same kind. */
        val updated = mutableListOf<Pair<Entry, Entry>>()
        val removed = mutableListOf<Path>()

        /** Copies, and where they go. */
        val added = mutableListOf<Pair<Entry, Path>>()
        val entries = mutableListOf(parent)
    }

    /**
     * Works out what to do with a [copy] of something. RFC 5842 section 2.3 says that whatever is already at a URL
     * must keep its other URLs, so files are overwritten and not replaced.
     */
    private fun plan(copy: Entry, target: Path, changes: Changes) {
        val existing = stat(target)
        if (existing != null) changes.entries += existing
        val members = existing?.takeIf { it.isDirectory == copy.isDirectory && it.device == copy.device }
            ?.let { if (it.isDirectory) listOrNull(it) else emptyList() }
        if (existing == null || members == null) {
            if (Files.exists(target, NOFOLLOW_LINKS)) changes.removed.add(target)
            changes.added += copy to target
            return
        }
        changes.updated += copy to existing
        val storedName = storedNames.of(existing)
        val copies = if (copy.isDirectory) children(copy.path) else emptyList()
        val places = copies.map { target.resolve(storedName(it.fileName.toString())) }
        changes.removed.addAll(members - places.toSet())
        for ((child, place) in copies.zip(places)) plan(statExisting(child), place, changes)
    }

    private fun changes(copy: Entry, target: Path) =
        Changes(statExisting(target.parent)).also { plan(copy, target, it) }

    /** The files in [directory], or null if the user may not list them. */
    private fun listOrNull(directory: Entry): List<Path>? = try {
        children(directory.path).filterNot { isReserved(it.fileName.toString()) }
    } catch (_: AccessDeniedException) {
        null
    }

    private fun children(directory: Path): List<Path> = Files.newDirectoryStream(directory).use { it.toList() }

    private inline fun <T> lockForChanges(copy: Entry, target: Path, block: (Changes) -> T): T {
        while (true) {
            val found = changes(copy, target)
            change(found.entries) {
                val locked = changes(copy, target)
                if (areSameFiles(locked.entries, found.entries)) return block(locked)
            }
        }
    }

    private fun areSameFiles(some: List<Entry>, others: List<Entry>) =
        some.size == others.size && some.zip(others).all { (a, b) -> a.isSameFile(b) }

    /** Makes [target], which [path] leads to, the same as [copy], and uses up the copy. */
    private fun apply(
        copy: Entry,
        target: Path,
        path: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (existing: Entry?) -> Unit,
    ): TransferResult = lockForChanges(copy, target) { changes ->
        val existing = stat(target)
        check(existing)
        val isReplaced = target in changes.removed
        if (existing == null && isReplaced) throw StoreException(Reason.NameNotAllowed)
        requireTokenToCopy(copy, existing, target, path, lockTokens)
        requirePlace(target, position, lockTokens)
        val isAllDone = { result: TransferResult -> result.failures.isEmpty() }
        if (existing != null && !isReplaced) {
            updating(existing, position, isAllDone) { apply(changes, copy, target, existing, lockTokens) }
        } else {
            placing(changes.parent, target, copy, position, isDone = isAllDone) {
                apply(changes, copy, target, existing, lockTokens)
            }
        }
    }

    private fun apply(
        changes: Changes,
        copy: Entry,
        target: Path,
        existing: Entry?,
        lockTokens: Set<String>,
    ): TransferResult {
        val isReplaced = target in changes.removed
        val failures = mutableListOf<ResourceFailure>()
        for ((_, member) in changes.updated) if (member.path != target) {
            val locks = locksOn(member, inherited = emptyList())
            collect(failures, member) { requireToken(locks, pathOf(member), lockTokens) }
        }
        for (removed in changes.removed) findObstacles(removed, changes.parent.device, lockTokens, failures)
        if (failures.isEmpty()) {
            val locks = if (existing != null && isReplaced) locksAt(existing) else emptyList()
            for (removed in changes.removed) deleteTree(removed, changes.parent.device, lockTokens, failures)
            // Locks count only at their own root, so these take effect as part of the rename.
            if (failures.isEmpty() && locks.isNotEmpty()) writeLocks(copy.path, locks)
        }
        if (failures.isEmpty()) {
            for ((source, member) in changes.updated) collect(failures, member) { overwrite(member, source) }
            for ((source, place) in changes.added) collect(failures, source, place) { add(source, place) }
        }
        val result = if (failures.isEmpty()) resource(statExisting(target)) else null
        return TransferResult(existing == null, failures, result)
    }

    /** Copying over something changes it, not the collection that it is in, unless it is of another kind. */
    private fun requireTokenToCopy(
        source: Entry,
        existing: Entry?,
        target: Path,
        path: ResourcePath,
        lockTokens: Set<String>,
    ) {
        if (existing != null && existing.isDirectory == source.isDirectory) return requireToken(existing, lockTokens)
        existing?.let { requireToken(locksAt(it), path, lockTokens) }
        requireToken(statExisting(target.parent), lockTokens)
    }

    private fun add(copy: Entry, target: Path) {
        extendLocks(copy, toPath(target), locksOn(statExisting(target.parent)).filter { it.isInfinite })
        Files.move(copy.path, target, ATOMIC_MOVE)
    }

    /** Makes [existing] the same as [copy]. Its owner and ACL stay, but it is a program only if the copy is. */
    private fun overwrite(existing: Entry, copy: Entry) {
        update(copy, existing)
        if (existing.isDirectory) return
        try {
            setExecutable(existing, copy.isExecutable)
        } catch (_: FileSystemException) {
            // Only the file's owner may do this. The content is already written, so carry on.
        }
    }

    /** Gives [existing] the content of [copy], and the attributes that are [wanted] in place of its own. */
    private fun update(copy: Entry, existing: Entry, wanted: (String) -> Boolean = ::isCopied) {
        if (!existing.isDirectory) FileChannel.open(copy.path, READ).use { requireRoom(it, existing) }
        val previous = readAnyway { attributesToCopy(existing.path, wanted) }
        try {
            replaceAttributes(existing.path, attributesToCopy(copy.path, wanted), wanted)
            if (!existing.isDirectory) FileChannel.open(copy.path, READ).use { replaceContent(it, existing) }
        } catch (e: IOException) {
            try {
                replaceAttributes(existing.path, previous, wanted)
            } catch (again: IOException) {
                e.addSuppressed(again)
            }
            throw e
        }
    }

    private fun replaceAttributes(path: Path, attributes: Map<String, ByteArray>, wanted: (String) -> Boolean) {
        val names = readAnyway { attributeView(path).list() }
        for (name in names.filter(wanted) - attributes.keys) replaceAttribute(path, name, null)
        for ((name, value) in attributes) replaceAttribute(path, name, value)
    }

    /** Reports a failure at or beneath the path [stored] with the spelling of the path that was [requested]. */
    private fun ResourceFailure.requestedAs(requested: ResourcePath, stored: ResourcePath): ResourceFailure =
        if (requested == stored || !path.isWithin(stored)) this
        else ResourceFailure(path.moved(stored, requested), isCollection, cause)

    /** Runs [block], adding any failure to [failures] as one of [entry], which is at [path] or going there. */
    private inline fun collect(
        failures: MutableList<ResourceFailure>,
        entry: Entry,
        path: Path = entry.path,
        block: () -> Unit,
    ) {
        val cause = try {
            return block()
        } catch (e: StoreException) {
            e
        } catch (e: IOException) {
            StoreException(reasonFor(e), e)
        }
        failures += ResourceFailure(toPath(path), entry.isDirectory, cause)
    }

    private fun discard(temporary: Path) {
        stat(temporary)?.let { deleteTree(temporary, it.device, emptySet(), mutableListOf()) }
    }

    override suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = io {
        val source = resolve(from) ?: throw StoreException(Reason.NotFound)
        if (stored(to).isWithin(pathOf(source))) throw StoreException(Reason.Forbidden)
        val target = transferTarget(source, to)
        lockForRename(source.path, target) { rename ->
            val replaced = rename.replaced
            val isSameFile = replaced?.isSameFile(rename.source) == true
            // With no other path, this is another spelling of its name.
            if (isSameFile && !rename.source.isShared) throw StoreException(Reason.Forbidden)
            check(resource(rename.source), replaced?.let { resource(it) })
            requirePossible(rename, target)
            requireToken(locksAt(rename.source), from, lockTokens)
            requireToken(statExisting(source.path.parent), lockTokens)
            replaced?.let { requireToken(locksAt(it), to, lockTokens) }
            requireToken(rename.parent, lockTokens)

            val failures = mutableListOf<ResourceFailure>()
            val lockedMembers = mutableListOf<Entry>()
            forEachWithin(rename.source) { member ->
                val locks = locksAt(member)
                if (locks.isNotEmpty()) lockedMembers += member
                collect(failures, member) { requireToken(locks, pathOf(member), lockTokens) }
            }
            if (replaced != null) findObstacles(target, rename.parent.device, lockTokens, failures)
            if (failures.isNotEmpty()) {
                val requested = failures.map {
                    it.requestedAs(from, pathOf(rename.source)).requestedAs(to, toPath(target))
                }
                return@io TransferResult(replaced == null, requested)
            }

            val renamed = source.name.takeIf { source.path.parent == target.parent }
            placing(rename.parent, target, rename.source, position, renamed) {
                if (isSameFile) {
                    // A rename would do nothing, because both are the same file already.
                    unlinking(rename.source) { Files.delete(source.path) }
                } else {
                    moveInto(rename, target)
                    // The source's own locks have stopped counting, but must not come back if it is moved back.
                    forgetLocks((lockedMembers + rename.source).map { target.resolve(source.path.relativize(it.path)) })
                }
            }
            TransferResult(replaced == null, failures, resource(statExisting(target)))
        }
    }

    private fun moveInto(rename: Rename, target: Path) {
        val source = rename.source
        val keptLocks = rename.replaced?.let { locksAt(it) }.orEmpty()
        extendLocks(source, toPath(target), locksOn(rename.parent).filter { it.isInfinite }, keptLocks)
        // Locks count only at their own root, so these take effect as part of the rename.
        if (keptLocks.isNotEmpty()) writeLocks(source.path, directLocks(source) + keptLocks)
        replace(rename, target) { Files.move(source.path, target, ATOMIC_MOVE) }
        if (rename.replaced != null && rename.replacesFile) ensureNewer(target, rename.replaced.modified)
    }

    /** Runs [place], which puts something new at [target]. If that fails, what was there comes back. */
    private fun replace(rename: Rename, target: Path, place: () -> Unit) {
        val replaced = rename.replaced ?: return place()
        if (rename.replacesFile) return unlinking(replaced, place)
        val aside = temporarySibling(target)
        Files.move(target, aside, ATOMIC_MOVE)
        try {
            place()
        } catch (e: IOException) {
            Files.move(aside, target, ATOMIC_MOVE)
            throw e
        }
        discard(aside)
    }

    /**
     * Runs [unlink], which removes [entry] from its collection. The file may have other paths, but locks that
     * were taken out here must go, or they would come back if the file did.
     */
    private fun unlinking(entry: Entry, unlink: () -> Unit) {
        val attributes = if (entry.isShared) attributesOf(entry) else emptyMap()
        val remaining = directLocks(entry, attributes).filter { it.root != pathOf(entry) }
        if (recordedLocks(entry, attributes).size == remaining.size) return unlink()
        forgetLocks(entry.path, remaining)
        try {
            unlink()
        } catch (e: IOException) {
            replaceAttribute(entry.path, LOCKS, attributes[LOCKS])
            throw e
        }
    }

    /** Removes locks that no longer count from what is at [paths]. */
    private fun forgetLocks(paths: List<Path>) {
        for (path in paths) stat(path)?.let { forgetLocks(path, directLocks(it)) }
    }

    private fun forgetLocks(path: Path, remaining: List<Lock>) {
        try {
            writeLocks(path, remaining)
        } catch (_: FileSystemException) {
            // The user may not change the file. The other locks do not count where they are now.
        }
    }

    /**
     * Prepares [source] to become [path], where [inherited] locks cover the collection. That fails if they conflict
     * with locks that files in the source have because of their other paths. The locks [atPath] are for it alone.
     */
    private fun extendLocks(
        source: Entry,
        path: ResourcePath,
        inherited: List<Lock>,
        atPath: List<Lock> = emptyList(),
    ) {
        if (inherited.isEmpty() && atPath.isEmpty()) return
        val from = pathOf(source)
        val shared = listOf(source).filterTo(mutableListOf()) { it.isShared }
        forEachWithin(source) { if (it.isShared) shared += it }
        for (file in shared) {
            val isSource = file === source
            val remaining = directLocks(file).filterNot { it.root.isWithin(from) } + locksOnOtherPaths(file, from)
            requireCompatible(remaining, if (isSource) inherited + atPath else inherited, pathOf(file))
            if (inherited.isNotEmpty()) recordBinding(file, pathOf(file).moved(from, path))
        }
    }

    /** Fails if something that has the locks [existing] cannot also have the locks [added]. */
    private fun requireCompatible(existing: List<Lock>, added: List<Lock>, path: ResourcePath) {
        for (lock in added) {
            val conflict = existing.find { it.token != lock.token && (it.isExclusive || lock.isExclusive) } ?: continue
            throw LockedException(conflict, path, isConflict = true)
        }
    }

    override suspend fun bind(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): Boolean = io {
        val source = resolve(from) ?: throw StoreException(Reason.NotFound)
        if (source.isDirectory) throw StoreException(Reason.IsCollection) // a directory cannot have hard links
        val target = newMember(to)
        lockForRename(source.path, target) { rename ->
            val replaced = rename.replaced
            check(resource(rename.source), replaced?.let { resource(it) })
            requireToken(rename.parent, lockTokens)
            replaced?.let { requireToken(locksAt(it), to, lockTokens) }
            if (replaced?.isSameFile(rename.source) == true) {
                updating(replaced, position) {}
                return@io false
            }
            requireAvailable(rename, target)
            if (replaced != null) requireDeletable(target, rename.parent, lockTokens)
            placing(rename.parent, target, rename.source, position) { link(rename, target) }
            replaced == null
        }
    }

    private fun link(rename: Rename, target: Path) {
        val source = rename.source
        val from = pathOf(source)
        val to = toPath(target)
        val inherited = locksOn(rename.parent).filter { it.isInfinite }
        val keptLocks = rename.replaced?.let { locksAt(it) }.orEmpty()
        requireCompatible(locksOn(source), inherited + keptLocks, from)
        if (inheritedLocks(source).isNotEmpty()) recordBinding(source, from)
        if (inherited.isNotEmpty()) recordBinding(source, to)
        // Any old locks at the new path must not come back.
        val hasOldLocks = recordedLocks(source, attributesOf(source)).any { it.root == to }
        if (hasOldLocks || keptLocks.isNotEmpty()) writeLocks(source.path, directLocks(source) + keptLocks)
        // Linked under a hidden name first, because only a rename can replace something.
        val link = temporarySibling(target)
        try {
            Files.createLink(link, source.path)
            replace(rename, target) { Files.move(link, target, ATOMIC_MOVE) }
        } finally {
            Files.deleteIfExists(link)
        }
    }

    /** The file system path for the destination of a copy or move. */
    private fun transferTarget(source: Entry, to: ResourcePath): Path {
        // Replacing it would delete the source.
        if (pathOf(source).isWithin(stored(to))) throw StoreException(Reason.Forbidden)
        return newMember(to)
    }

    /** Finds likely failures before anything is changed. */
    private fun requirePossible(rename: Rename, target: Path) {
        val source = rename.source
        requireAvailable(rename, target)
        val isPermitted = !isStuck(source) && canChange(source.path.parent) &&
            (!source.isDirectory || canChange(source.path))
        if (!isPermitted) throw StoreException(Reason.NotPermitted)
        if (source.isDirectory && containsMount(source.path)) throw StoreException(Reason.Forbidden)
    }

    /** Fails if [target] is something that is not a resource, or on a different dataset from the source. */
    private fun requireAvailable(rename: Rename, target: Path) {
        if (rename.replaced == null && Files.exists(target, NOFOLLOW_LINKS)) throw StoreException(Reason.NameNotAllowed)
        if (rename.source.device != rename.parent.device) throw StoreException(Reason.DifferentDataset)
    }

    /** Whether the user can add and remove members of [directory]. */
    private fun canChange(directory: Path): Boolean =
        isAllowed(directory, PosixAcl.bits(Access.Write, isDirectory = true))

    private fun access(entry: Entry): Set<Access> =
        Access.entries.filterTo(mutableSetOf()) { isAllowed(entry.path, PosixAcl.bits(it, entry.isDirectory)) }

    /** Whether the user has the permission [bits] (read 4, write 2, execute 1). */
    private fun isAllowed(path: Path, bits: Int): Boolean {
        if (systemUser != null) return NativeCalls.isAllowed(path, bits)
        // Java can say only for the user that runs the process.
        return (bits and 4 == 0 || Files.isReadable(path)) && (bits and 2 == 0 || Files.isWritable(path)) &&
            (bits and 1 == 0 || Files.isExecutable(path))
    }

    private val userId: Int by lazy { systemUser?.id ?: ownerOf(Path.of("/proc/self/")) }

    /** Whether the user may change the permissions of [entry]. */
    private fun isOwn(entry: Entry) = userId == entry.owner || userId == 0

    /** Whether [entry] is in a directory like `/tmp`, where users can move and delete only what is their own. */
    private fun isStuck(entry: Entry): Boolean {
        val directory = entry.path.parent
        val mode = Files.getAttribute(directory, "unix:mode", NOFOLLOW_LINKS) as Int
        return mode and STICKY != 0 && !isOwn(entry) && userId != ownerOf(directory)
    }

    private fun ownerOf(path: Path) = Files.getAttribute(path, "unix:uid") as Int

    /** Whether a dataset is mounted beneath [directory]. A rename would move it only until it is next mounted. */
    private fun containsMount(directory: Path): Boolean =
        Mount.all().any { it.point != directory && it.point.startsWith(directory) }

    /** The current state of everything that a rename affects. */
    private class Rename(val source: Entry, val replaced: Entry?, val parent: Entry) {
        val entries = listOfNotNull(source, replaced, parent)
        val replacesFile = replaced != null && !replaced.isDirectory && !source.isDirectory
    }

    private fun statForRename(source: Path, target: Path) =
        Rename(statExisting(source), stat(target), statExisting(target.parent))

    private inline fun <T> lockForRename(source: Path, target: Path, block: (Rename) -> T): T {
        while (true) {
            val found = statForRename(source, target)
            change(found.entries) {
                val locked = statForRename(source, target)
                if (areSameFiles(locked.entries, found.entries)) return block(locked)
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
            requireToken(locksAt(current), path, lockTokens)
            requireToken(parent, lockTokens)
            deleteTree(current.path, parent.device, lockTokens, failures)
        }
        failures.map { it.requestedAs(path, pathOf(entry)) }
    }

    override suspend fun unbind(path: ResourcePath, lockTokens: Set<String>): Unit = io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        val parent = statExisting(entry.path.parent)
        change(listOf(entry, parent)) {
            val current = statExisting(entry.path)
            requireToken(parent, lockTokens)
            requireToken(locksAt(current), path, lockTokens)
            requireDeletable(current.path, parent, lockTokens)
            if (current.isDirectory) {
                // It goes all at once this way.
                val aside = temporarySibling(current.path)
                Files.move(current.path, aside, ATOMIC_MOVE)
                discard(aside)
            } else {
                unlinking(current) { Files.delete(current.path) }
            }
        }
    }

    /** Fails if [path], or anything in it, cannot be deleted. */
    private fun requireDeletable(path: Path, parent: Entry, lockTokens: Set<String>) {
        val obstacles = mutableListOf<ResourceFailure>()
        findObstacles(path, parent.device, lockTokens, obstacles)
        obstacles.firstOrNull()?.let { throw MemberException(it) }
    }

    /**
     * Finds what would stop [path] and everything in it being deleted. The [device] is the dataset that it should be
     * on: a mount point cannot be removed.
     */
    private fun findObstacles(
        path: Path,
        device: Long,
        lockTokens: Set<String>,
        failures: MutableList<ResourceFailure>,
    ) {
        val entry = stat(path) ?: return // a symlink or special file
        collect(failures, entry) {
            if (entry.device != device) throw StoreException(Reason.Forbidden)
            if (isStuck(entry) || !canChange(path.parent)) throw StoreException(Reason.NotPermitted)
            requireToken(locksAt(entry), pathOf(entry), lockTokens)
            if (entry.isDirectory) for (child in children(path)) if (!isSnapshotDirectory(child)) {
                findObstacles(child, device, lockTokens, failures)
            }
        }
    }

    private fun isSnapshotDirectory(path: Path) = path.fileName.toString() == SNAPSHOT_DIRECTORY

    /** Returns whether [path] is gone. A directory is kept if anything in it could not be deleted. */
    private fun deleteTree(
        path: Path,
        device: Long,
        lockTokens: Set<String>,
        failures: MutableList<ResourceFailure>,
    ): Boolean {
        val entry = stat(path)
        if (entry == null) {
            Files.deleteIfExists(path) // a symlink or special file
            return true
        }
        var isGone = false
        collect(failures, entry) {
            // Never empty a dataset that is mounted inside this one: its mount point cannot be removed.
            if (entry.device != device) throw StoreException(Reason.Forbidden)
            requireToken(locksAt(entry), pathOf(entry), lockTokens)
            // A failure does not stop the rest being deleted. Removing entries in `.zfs` would destroy snapshots.
            val isEmpty = !entry.isDirectory || children(path).filterNot { isSnapshotDirectory(it) }
                .map { deleteTree(it, device, lockTokens, failures) }
                .all { it }
            if (isEmpty) {
                unlinking(entry) { Files.deleteIfExists(path) }
                isGone = true
            }
        }
        return isGone
    }

    override suspend fun lock(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String>,
        position: Position?,
        check: (Resource?) -> Unit,
    ): LockResult = io {
        changes.write {
            val existing = resolve(path)
            check(existing?.let { resource(it) })
            if (existing != null) lockExisting(existing, path, request)
            else lockNew(path, request, lockTokens, position)
        }
    }

    private fun lockExisting(entry: Entry, path: ResourcePath, request: LockRequest): LockResult {
        requireCompatible(request, locksOn(entry), path)
        if (request.isInfinite && entry.isDirectory) includeMembers(entry, request)
        val lock = newLock(pathOf(entry), entry.isDirectory, request)
        writeLocks(entry.path, directLocks(entry) + lock)
        return LockResult(false, lock, resource(entry))
    }

    /** Checks that nothing in [directory] rules out a lock on all of it, and prepares files with other paths. */
    private fun includeMembers(directory: Entry, request: LockRequest) {
        val shared = mutableListOf<Entry>()
        forEachWithin(directory) { member ->
            if (member.isShared) shared += member
            forMember(member) { requireCompatible(request, locksOn(member, inherited = emptyList()), pathOf(member)) }
        }
        for (file in shared) forMember(file) { recordBinding(file, pathOf(file)) }
    }

    /** Runs [block], reporting any failure as one of [member]. */
    private inline fun forMember(member: Entry, block: () -> Unit) {
        val cause = try {
            return block()
        } catch (e: StoreException) {
            e
        } catch (e: FileSystemException) {
            StoreException(reasonFor(e), e)
        }
        throw MemberException(ResourceFailure(pathOf(member), member.isDirectory, cause))
    }

    private fun lockNew(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String>,
        position: Position?,
    ): LockResult {
        val target = newMember(path)
        val parent = statExisting(target.parent)
        requireCompatible(request, locksOn(parent).filter { it.isInfinite }, path)
        requireToken(parent, lockTokens)
        val lock = newLock(toPath(target), false, request)
        createEmpty(target, parent, position) { writeLocks(it, listOf(lock)) }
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

    private fun requireCompatible(request: LockRequest, locks: List<Lock>, path: ResourcePath) {
        val conflict = locks.firstOrNull { it.isExclusive || request.isExclusive } ?: return
        throw LockedException(conflict, path, isConflict = true)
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
    private fun requireToken(entry: Entry, tokens: Set<String>) = requireToken(locksOn(entry), pathOf(entry), tokens)

    private fun requireToken(locks: List<Lock>, path: ResourcePath, tokens: Set<String>) {
        if (locks.isNotEmpty() && locks.none { it.isUsable(tokens) }) {
            throw LockedException(locks.first(), path, isConflict = false)
        }
    }

    /** Only the creator of a lock can use its token (RFC 4918 section 6.4). */
    private fun Lock.isUsable(tokens: Set<String>) = token in tokens && creator == user

    /** Every lock that covers [entry]. */
    private fun locksOn(
        entry: Entry,
        attributes: Map<String, ByteArray> = attributesOf(entry),
        inherited: List<Lock> = inheritedLocks(entry),
    ): List<Lock> =
        (directLocks(entry, attributes) + inherited + locksOnOtherPaths(entry, attributes = attributes))
            .distinctBy { it.token }

    /** The locks that protect the path of [entry], and not only the file there (RFC 5842 section 9). */
    private fun locksAt(entry: Entry): List<Lock> = directLocks(entry).filter { it.root == pathOf(entry) }

    private fun inheritedLocks(entry: Entry): List<Lock> =
        generateSequence(entry.path.parent) { it.parent }
            .takeWhile { it.startsWith(root) }
            .mapNotNull { stat(it) }
            .flatMap { directLocks(it) }
            .filter { it.isInfinite }
            .toList()

    /**
     * The locks on the collections that [entry] is in by way of its other paths, except those within [ignored].
     * Only recorded paths are known: ZFS cannot say where a file's hard links are.
     */
    private fun locksOnOtherPaths(
        entry: Entry,
        ignored: ResourcePath = pathOf(entry),
        attributes: Map<String, ByteArray> = attributesOf(entry),
    ): List<Lock> {
        if (!entry.isShared) return emptyList()
        return asServer {
            bindings(attributes).filterNot { it.isWithin(ignored) }
                .mapNotNull { resolve(it) }
                .filter { it.isSameFile(entry) }
                .flatMap { inheritedLocks(it) }
        }
    }

    /** The recorded paths of a file that has several. Other programs may have made them out of date. */
    private fun bindings(attributes: Map<String, ByteArray>): List<ResourcePath> =
        attributes[BINDINGS]?.let { runCatching { parseBindingsAttribute(it) }.getOrNull() }.orEmpty()

    /**
     * Records that [file] is at [path], or is about to be. That lets a lock on a collection which [path] is in
     * protect the file everywhere, so it has to be done for every file with several paths that is in one.
     */
    private fun recordBinding(file: Entry, path: ResourcePath): Unit = recording.withLock {
        val recorded = bindings(attributesOf(file))
        if (path in recorded) return
        val content = bindingsAttribute(recorded + path).takeIf { it.size <= MAX_BINDINGS_SIZE }
            ?: bindingsAttribute(recorded.filter { leadsTo(it, file) } + path)
        if (content.size > MAX_BINDINGS_SIZE) throw StoreException(Reason.InsufficientStorage)
        replaceAttribute(file.path, BINDINGS, content)
    }

    /** Visits everything in [directory], at any depth, even what the user cannot see. */
    private fun forEachWithin(directory: Entry, visit: (Entry) -> Unit) = asServer {
        val pending = ArrayDeque(listOf(directory).filter { it.isDirectory })
        while (pending.isNotEmpty()) {
            val members = try {
                membersOf(pending.removeLast())
            } catch (_: FileSystemException) {
                continue // unreadable, or just deleted
            }
            for (member in members) {
                visit(member)
                if (member.isDirectory) pending += member
            }
        }
    }

    /**
     * The locks taken out on [entry] itself. A lock counts only while its root still leads to the same
     * file, so one that was copied or renamed by another program is ignored.
     */
    private fun directLocks(entry: Entry, attributes: Map<String, ByteArray> = attributesOf(entry)): List<Lock> =
        recordedLocks(entry, attributes).filter { it.root == pathOf(entry) || leadsTo(it.root, entry) }

    /** Whether [path] leads to the same file as [entry], even if the user cannot see that. */
    private fun leadsTo(path: ResourcePath, entry: Entry) = asServer { resolve(path)?.isSameFile(entry) == true }

    /** The locks stored with [entry], which may no longer count. */
    private fun recordedLocks(entry: Entry, attributes: Map<String, ByteArray>): List<Lock> {
        val content = attributes[LOCKS] ?: return emptyList()
        // If the attribute is damaged there is no telling who held the locks, so let the file be used again.
        return runCatching { parseLockAttribute(content, entry.isDirectory, clock.instant()) }.getOrDefault(emptyList())
    }

    private fun writeLocks(path: Path, locks: List<Lock>) {
        val content = if (locks.isEmpty()) null else lockAttribute(locks)
        if (content != null && !isReadable(content)) throw StoreException(Reason.InsufficientStorage)
        replaceAttribute(path, LOCKS, content)
    }

    /** An owner that is nested too deeply to be read back would take every lock on the resource with it. */
    private fun isReadable(locks: ByteArray) =
        locks.size <= MAX_LOCKS_SIZE && runCatching { parseDocument(locks) }.isSuccess

    private fun pathOf(entry: Entry) = toPath(entry.path)

    private fun toPath(path: Path) =
        ResourcePath(if (path == root) emptyList() else root.relativize(path).map { it.toString() })

    private fun stat(path: Path): Entry? = Entry.at(path)

    private fun statExisting(path: Path): Entry = stat(path) ?: throw StoreException(Reason.NotFound)

    /** Resolves one segment at a time, because the kernel would follow symlinks in parent directories. */
    private fun resolve(path: ResourcePath): Entry? {
        var entry = stat(root) ?: return null
        for (name in path.segments) {
            if (!entry.isDirectory) return null
            entry = stat(placeOf(entry, name) ?: return null) ?: return null
        }
        return entry
    }

    /** Where the member of [directory] called [name] is, or would be. Null if no resource can have that name. */
    private fun placeOf(directory: Entry, name: String): Path? =
        storedNames.of(directory)(name).takeUnless { isReserved(it) }?.let { directory.path.resolve(it) }

    /** The same path with every name as it is stored, as far as there is something there that can be seen. */
    private fun stored(path: ResourcePath): ResourcePath {
        var directory = stat(root)
        val segments = path.segments.map { name ->
            val place = directory?.takeIf { it.isDirectory }?.let { placeOf(it, name) }
            directory = try {
                place?.let { stat(it) }
            } catch (_: AccessDeniedException) {
                null
            }
            place?.fileName?.toString() ?: name
        }
        return ResourcePath(segments)
    }

    /** The file system path for a resource that may not exist yet, in a collection that must. */
    private fun newMember(path: ResourcePath): Path {
        if (path.isRoot) throw StoreException(Reason.IsCollection)
        val parent = resolve(path.parent)
        if (parent == null || !parent.isDirectory) throw StoreException(Reason.ParentNotFound)
        return placeOf(parent, path.name) ?: throw StoreException(Reason.NameNotAllowed)
    }

    /** In the target's own directory, so that it inherits the right default ACL and can be linked. */
    private fun temporarySibling(target: Path): Path = temporaryMember(target.parent)

    private fun temporaryMember(directory: Path): Path = directory.resolve(UPLOAD_PREFIX + UUID.randomUUID())

    private fun attributesOf(entry: Entry): Map<String, ByteArray> = try {
        readAttributes(entry.path)
    } catch (_: FileSystemException) {
        // Unreadable, or just deleted. The resource itself can still be listed, but its locks always count.
        try {
            asServer { readAttributes(entry.path).filterKeys { it in ATTRIBUTES_NOT_COPIED } }
        } catch (_: FileSystemException) {
            emptyMap()
        }
    }

    private fun resource(
        entry: Entry,
        inherited: List<Lock> = inheritedLocks(entry),
        attributes: Map<String, ByteArray> = attributesOf(entry),
    ): Resource {
        val redirect = redirect(entry) { attributes }
        val canHaveVersions = lazy {
            redirect == null && snapshots.datasetOf(if (entry.isDirectory) entry.path else entry.path.parent) != null
        }
        return Resource(
            isCollection = entry.isDirectory,
            created = entry.created.toInstant(),
            modified = entry.modified.toInstant(),
            length = if (entry.isDirectory) 0 else entry.size,
            etag = if (entry.isDirectory || redirect != null) null else etag(entry),
            contentType = attributes[CONTENT_TYPE]?.decodeToString(),
            redirect = redirect,
            orderingType = if (entry.isDirectory) order(attributes)?.type else null,
            locks = locksOn(entry, attributes, inherited),
            canChangePermissions = isOwn(entry),
            access = lazy { asUser { access(entry) } },
            permissions = lazy { asUser { permissions(entry) } },
            properties = lazy { readableProperties(attributes) },
            quota = lazy { if (entry.isDirectory) asUser { quota(entry.path) } else null },
            id = lazy { asUser { id(entry) } },
            sync = lazy { if (entry.isDirectory) userSyncOf(entry.path) else null },
            canHaveVersions,
            versions = lazy { if (entry.isDirectory || !canHaveVersions.value) null else versionsOf(entry) },
            hasOtherBindings = entry.isShared,
            isExecutable = if (entry.isDirectory || redirect != null) null else entry.isExecutable,
        )
    }

    private fun etag(entry: Entry): String = entry.modified.toInstant().let {
        "\"%x-%x-%x.%x\"".format(entry.inode, entry.size, it.epochSecond, it.nano)
    }

    /** One damaged attribute must not make a whole collection unlistable. */
    private fun readableProperties(attributes: Map<String, ByteArray>): Map<QName, Element> =
        runCatching { properties(attributes) }.getOrDefault(emptyMap())

    /** Null if [entry] has just been deleted, or the application does not allow native calls. */
    private fun permissions(entry: Entry): Permissions? = try {
        Permissions(entry.owner, entry.group, acl(entry).permissions(entry.isDirectory))
    } catch (_: FileSystemException) {
        null
    } catch (_: IllegalCallerException) {
        null
    }

    private fun acl(entry: Entry): PosixAcl =
        NativeCalls.attribute(entry.path, ACL)?.let { PosixAcl.parse(it) } ?: PosixAcl.ofMode(entry.mode)

    override suspend fun updatePermissions(
        path: ResourcePath,
        lockTokens: Set<String>,
        update: (Resource) -> Map<Grantee, Set<Access>>,
    ): Unit = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        change(entry) {
            val current = statExisting(entry.path)
            if (!current.isSameFile(entry)) throw StoreException(Reason.NotFound)
            val permissions = update(resource(current))
            requireToken(current, lockTokens)
            writeAcl(current, acl(current).with(permissions, current.isDirectory))
        }
    }

    /** ZFS gives whatever is created in a directory the default ACL of that directory. */
    private fun writeAcl(entry: Entry, acl: PosixAcl) {
        val content = acl.toByteArray()
        val previous = if (entry.isDirectory) NativeCalls.attribute(entry.path, DEFAULT_ACL) else null
        if (entry.isDirectory) {
            val forMembers = acl.forMembers(entry.owner, entry.group)
            NativeCalls.replaceAttribute(entry.path, DEFAULT_ACL, forMembers.toByteArray())
        }
        try {
            if (NativeCalls.replaceAttribute(entry.path, ACL, content)) return
        } catch (e: IOException) {
            if (entry.isDirectory) NativeCalls.replaceAttribute(entry.path, DEFAULT_ACL, previous)
            throw e
        }
        // The dataset does not have acltype=posix.
        if (!acl.isMinimal) throw StoreException(Reason.NamedPermissionsNotSupported)
        setMode(entry.path, entry.mode and SPECIAL_BITS or acl.mode)
    }

    /** Null if something else is now at the same path, or the application does not allow native calls. */
    private fun id(entry: Entry): UUID? = try {
        NativeCalls.fileId(entry.path)?.takeIf { stat(entry.path)?.isSameFile(entry) == true }
    } catch (_: FileSystemException) {
        null
    } catch (_: IllegalCallerException) {
        null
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

    /** Null if there is no such attribute. */
    private fun UserDefinedFileAttributeView.readBytes(name: String): ByteArray? {
        fun read(capacity: Int): ByteArray {
            val buffer = ByteBuffer.allocate(capacity)
            read(name, buffer)
            return buffer.array().copyOf(buffer.position())
        }
        return try {
            try {
                read(size(name))
            } catch (_: FileSystemException) {
                read(MAX_ATTRIBUTE_SIZE) // it may have become longer since its size was read
            }
        } catch (e: FileSystemException) {
            if (SystemError.NoData.isCauseOf(e)) null else throw e
        }
    }

    /** The attributes that are [wanted]. Others can change while this runs. */
    private fun UserDefinedFileAttributeView.readAll(wanted: (String) -> Boolean): Map<String, ByteArray> =
        list().filter(wanted).mapNotNull { name -> readBytes(name)?.let { name to it } }.toMap()

    private fun replaceAttribute(path: Path, name: String, value: ByteArray?) {
        val view = attributeView(path)
        try {
            if (value != null) view.write(name, ByteBuffer.wrap(value)) else if (name in view.list()) view.delete(name)
        } catch (e: AccessDeniedException) {
            // Java also needs permission to read the file, which the user may not have.
            try {
                NativeCalls.replaceAttribute(path, "user.$name", value)
            } catch (_: IllegalCallerException) {
                throw e
            }
        }
    }

    /** For what a change must not lose: runs [read] as the server if the user may not read the file. */
    private fun <T> readAnyway(read: () -> T): T = try {
        read()
    } catch (_: AccessDeniedException) {
        asServer(read)
    }

    private fun readAttributes(path: Path): Map<String, ByteArray> {
        val view = attributeView(path)
        return view.readAll { it in ATTRIBUTES_READ }
    }

    private fun writeAttributes(path: Path, upload: Upload) {
        upload.contentType?.let { replaceAttribute(path, CONTENT_TYPE, it.toByteArray()) }
        if (upload.properties.isNotEmpty()) {
            writeProperties(path, properties(readAnyway { readAttributes(path) }) + upload.properties)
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
        val previous = readAnyway { readAttributes(path) }
        replaceAttribute(path, PROPERTIES, document(properties - CONTENT_LANGUAGE))
        val language = properties[CONTENT_LANGUAGE]?.textContent?.trim()
        if (language == language(previous)) return
        try {
            replaceAttribute(path, LANGUAGE, language?.toByteArray())
        } catch (e: IOException) {
            replaceAttribute(path, PROPERTIES, previous[PROPERTIES])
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
        e is AccessDeniedException || SystemError.NotPermitted.isCauseOf(e) -> Reason.NotPermitted
        SystemError.QuotaExceeded.isCauseOf(e) -> Reason.QuotaExceeded
        SystemError.NoSpaceLeft.isCauseOf(e) -> Reason.DiskFull
        SystemError.ArgumentListTooLong.isCauseOf(e) -> Reason.InsufficientStorage // an attribute over 64K
        SystemError.NameTooLong.isCauseOf(e) -> Reason.NameTooLong
        else -> Reason.Forbidden
    }

    /** The histories of the files with this [inode] that snapshots have at [path], by when they were created. */
    private fun historiesAt(path: Path, inode: Long): Map<FileTime, FileHistory> = asServer {
        val dataset = snapshots.datasetOf(path.parent)
        val saved = dataset?.let { snapshots.withVersionsOf(it, inode) }.orEmpty().mapNotNull { snapshot ->
            entryIn(snapshot, path)?.takeIf { !it.isDirectory && it.inode == inode }?.let { snapshot to it }
        }
        saved.groupBy { (_, entry) -> entry.created }.mapNotNull { (created, states) ->
            // While that time stays the same, so does everything else.
            val attributes = states.distinctBy { (_, entry) -> entry.changed }
                .associate { (_, entry) -> entry.changed to attributesOfVersion(entry) }
            val known = states.mapNotNull { (snapshot, entry) ->
                attributes[entry.changed]?.let { SavedState(snapshot, entry, it) }
            }
            if (known.isEmpty()) null else created to FileHistory(known)
        }.toMap()
    }

    /** What was at [path] in the [snapshot]. Null if there was nothing, or it cannot be read. */
    private fun entryIn(snapshot: Snapshots.Snapshot, path: Path): Entry? = try {
        var entry = stat(snapshot.path(snapshot.dataset.mountPoint))
        for (name in snapshot.dataset.mountPoint.relativize(path)) {
            entry = entry?.takeIf { it.isDirectory }?.let { stat(it.path.resolve(name)) }
        }
        entry
    } catch (_: FileSystemException) {
        null
    }

    /** Null if [entry] is not an ordinary file, or cannot be read. */
    private fun attributesOfVersion(entry: Entry): Map<String, ByteArray>? = try {
        val attributes = readAttributes(entry.path)
        if (redirect(entry) { attributes } == null) attributes.filterKeys { it in ATTRIBUTES_OF_VERSIONS } else null
    } catch (_: FileSystemException) {
        null
    }

    /** Null if there are no versions of [file]. */
    private fun historyOf(file: Entry): FileHistory? = historiesAt(file.path, file.inode)[file.created]

    private fun isCheckedIn(file: Entry, history: FileHistory): Boolean =
        asServer { attributesOfVersion(file) }?.let { history.isLatest(fingerprint(file, it)) } == true

    private fun versionsOf(file: Entry): Versions? {
        val history = historyOf(file) ?: return null
        val isCheckedIn = isCheckedIn(file, history)
        val path = pathOf(file)
        val all = history.versions.associateWith { version(path, it, history, isCheckedIn) }
        return Versions(all.values.toList(), all.getValue(history.latest), isCheckedIn)
    }

    override suspend fun versions(path: ResourcePath, version: String): List<Version> = io {
        val history = historyWith(path, version) ?: return@io emptyList()
        val file = try {
            asServer { resolve(path) }?.takeIf { isSameFile(it, history.latest.state.entry) }
        } catch (_: AccessDeniedException) {
            null
        }
        val isCheckedIn = file == null || isCheckedIn(file, history)
        history.versions.map { version(path, it, history, isCheckedIn) }
    }

    /** Whether what is [present] is the file that [saved] is from. A snapshot has another device number. */
    private fun isSameFile(present: Entry, saved: Entry) =
        present.inode == saved.inode && present.created == saved.created

    /** The history that the [version] with this ID is in, if there was one at [path]. */
    private fun historyWith(path: ResourcePath, version: String): FileHistory? {
        val id = VersionId.parse(version)
        if (id == null || path.isRoot || path.segments.any { isReserved(it) }) return null
        val names = asServer { stored(path) }.segments
        return historiesAt(names.fold(root) { directory, name -> directory.resolve(name) }, id.inode).values
            .find { history -> history.versions.any { it.id == id } }
    }

    private fun version(path: ResourcePath, saved: SavedVersion, history: FileHistory, isCheckedIn: Boolean): Version {
        val entry = saved.state.entry
        val attributes = saved.state.attributes
        val resource = Resource(
            isCollection = false,
            created = entry.created.toInstant(),
            modified = entry.modified.toInstant(),
            length = entry.size,
            etag = etag(entry),
            contentType = attributes[CONTENT_TYPE]?.decodeToString(),
            redirect = null,
            orderingType = null,
            locks = emptyList(),
            canChangePermissions = false,
            access = lazy { asUser { accessToVersion(entry, path) } },
            permissions = lazy { asUser { permissions(entry) } },
            properties = lazy { readableProperties(attributes) },
            quota = lazyOf(null),
            id = lazy { idOfVersion(path, saved.id) },
            sync = lazyOf(null),
            canHaveVersions = lazyOf(true),
            versions = lazyOf(null),
            isExecutable = entry.isExecutable,
        )
        return Version(
            saved.id.toString(),
            name = saved.state.snapshot.run { made?.toString() ?: label },
            resource,
            predecessor = saved.predecessor?.id?.toString(),
            successors = history.successorsOf(saved).map { it.id.toString() },
            isCheckedOut = !isCheckedIn && saved === history.latest,
        )
    }

    /**
     * What the user may do with a version. The permissions that it had then still count, because the snapshot has them
     * too. So do the present ones, so that taking away access to a file takes away its history.
     */
    private fun accessToVersion(entry: Entry, path: ResourcePath): Set<Access> {
        val canRead = Access.Read in access(entry) && try {
            val present = resolve(path)
            present == null || !isSameFile(present, entry) || Access.Read in access(present)
        } catch (_: AccessDeniedException) {
            false
        }
        return if (canRead) setOf(Access.Read) else emptySet()
    }

    /** A version is a resource of its own, and has a URL for each path of the file. */
    private fun idOfVersion(path: ResourcePath, version: VersionId): UUID? = try {
        val store = asServer { NativeCalls.fileId(root) }
        store?.let { uuid(it, (listOf(version.toString()) + path.segments).joinToString("/").toByteArray()) }
    } catch (_: IllegalCallerException) {
        null
    }

    private class ReadableVersion(val entry: Entry, val resource: Resource)

    private fun readableVersion(path: ResourcePath, version: String): ReadableVersion {
        val history = historyWith(path, version) ?: throw StoreException(Reason.NotFound)
        val saved = history.versions.first { it.id.toString() == version }
        return readableVersion(path, saved, history)
    }

    private fun readableVersion(path: ResourcePath, saved: SavedVersion, history: FileHistory): ReadableVersion {
        val resource = version(path, saved, history, isCheckedIn = true).resource
        if (Access.Read !in resource.access) throw StoreException(Reason.NotPermitted)
        return ReadableVersion(saved.state.entry, resource)
    }

    override suspend fun addVersion(
        path: ResourcePath,
        lockTokens: Set<String>,
        isWanted: (Resource) -> Boolean,
    ): Version? = io {
        val file = resolve(path) ?: throw StoreException(Reason.NotFound)
        historyOf(file) // this can take a while the first time, so not while holding up others
        change(file) {
            val current = statExisting(file.path)
            if (!current.isSameFile(file)) throw StoreException(Reason.NotFound)
            val resource = resource(current)
            val isWantedNow = isWanted(resource)
            requireToken(current, lockTokens)
            if (Access.Write !in resource.access) throw StoreException(Reason.NotPermitted)
            if (!isWantedNow) return@change null
            if (current.isDirectory || !resource.canHaveVersions) throw StoreException(Reason.Forbidden)
            // Without its properties there would be no telling later whether it has changed.
            if (asServer { attributesOfVersion(current) } == null) throw StoreException(Reason.NotPermitted)
            keepVersion(current)
            checkNotNull(versionsOf(current)).current
        }
    }

    /** Makes a snapshot because of [file], which can be the same as the version [restored] again. */
    private fun keepVersion(file: Entry, restored: VersionId? = null) {
        try {
            val dataset = snapshots.datasetOf(file.path.parent) ?: throw IOException("There cannot be snapshots")
            snapshots.createVersion(dataset, file.inode, restored)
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
    ): Resource = io {
        val file = resolve(path) ?: throw StoreException(Reason.NotFound)
        check(resource(file))
        change(file) {
            val current = statExisting(file.path)
            if (!current.isSameFile(file)) throw StoreException(Reason.NotFound)
            check(resource(current))
            requireToken(current, lockTokens)
            val history = if (current.isDirectory) null else historyOf(current)
            val wanted = history?.versions?.find { it.id.toString() == version }
            if (wanted == null || !isCheckedIn(current, history)) throw StoreException(Reason.Forbidden)
            if (wanted !== history.latest) restore(current, readableVersion(path, wanted, history), wanted.id, history)
            resource(statExisting(file.path))
        }
    }

    /** Makes [file] the same as [version] and keeps that in a snapshot, or leaves it as it was. */
    private fun restore(file: Entry, version: ReadableVersion, id: VersionId, history: FileHistory) {
        update(version.entry, file) { it in ATTRIBUTES_OF_VERSIONS }
        try {
            keepVersion(file, id)
        } catch (e: StoreException) {
            // Nothing would show that this is an earlier version, so do not leave it half done.
            runCatching {
                update(history.latest.state.entry, file) { it in ATTRIBUTES_OF_VERSIONS }
                Files.setLastModifiedTime(file.path, file.modified)
            }.onFailure { e.addSuppressed(it) }
            throw e
        }
    }

    private fun syncOf(directory: Path): CollectionSync? {
        val dataset = snapshots.datasetOf(directory) ?: return null
        val mounts = Mount.all().filter { it.point != directory && it.point.startsWith(directory) }
        val comparison = Comparison(
            mounts.map { mount -> directory.relativize(mount.point).map { it.toString() } }.toSet(),
            isReadable = { isAllowed(it.path, PosixAcl.bits(Access.Read, it.isDirectory)) },
            attributes = { readableAttributes(it.path).filterKeys { name -> name !in ATTRIBUTES_NOT_COPIED } },
        )
        return CollectionSync(snapshots, dataset, directory, comparison)
    }

    private fun readableAttributes(path: Path): Map<String, ByteArray> = try {
        readAttributes(path)
    } catch (_: FileSystemException) {
        emptyMap()
    }

    /** Finds out about the changes in [directory] as the user, whenever it is asked. */
    private fun userSyncOf(directory: Path): Sync? = asUser { syncOf(directory) }?.let { sync ->
        object : Sync {
            override val token: String get() = asUser { sync.token }

            override fun isCurrent(token: String): Boolean = asUser { sync.isCurrent(token) }
        }
    }

    override suspend fun changes(path: ResourcePath, token: String?, recurse: Boolean, limit: Int): SyncResult? = io {
        val directory = resolve(path)?.takeIf { it.isDirectory } ?: throw StoreException(Reason.NotFound)
        syncOf(directory.path)?.changes(token, recurse, limit)?.let { result ->
            val changes = result.differences.map {
                Change(ResourcePath(path.segments + it.path), it.isDirectory, it.kind)
            }
            SyncResult(changes, result.token.toString(), result.isComplete)
        }
    }

    override suspend fun removeExpired(): Unit = io { snapshots.destroyExpired(root) }

    private companion object {
        val logger = LoggerFactory.getLogger(ZfsStore::class.java)!!
        const val UPLOAD_PREFIX = RESERVED_PREFIX + "upload-"

        /** The bit in a directory's mode that restricts deletion. */
        const val STICKY = 0x200

        /** The bits in a mode that are not permissions: that one, and those that set the user and group. */
        const val SPECIAL_BITS = 0xE00

        /** In Linux, for one extended attribute. */
        const val MAX_ATTRIBUTE_SIZE = 64 * 1024

        /** The attributes that hold a file's ACL, and the one that new files in a directory get. */
        const val ACL = "system.posix_acl_access"
        const val DEFAULT_ACL = "system.posix_acl_default"

        // Extended attributes, in Linux's "user." namespace. The first two are freedesktop.org conventions.
        const val CONTENT_TYPE = "mime_type"
        const val LANGUAGE = "xdg.language"
        const val PROPERTIES = "kdav.properties"
        const val LOCKS = "kdav.locks"
        const val BINDINGS = "kdav.bindings"
        const val REDIRECT = "kdav.redirect"
        const val ORDER = "kdav.order"
        val ATTRIBUTES_READ = setOf(CONTENT_TYPE, LANGUAGE, PROPERTIES, LOCKS, BINDINGS, REDIRECT, ORDER)

        /** Attributes that a copy does not get, and does not lose if it is overwritten. */
        val ATTRIBUTES_NOT_COPIED = setOf(LOCKS, BINDINGS)

        /** What a version has besides the content. */
        val ATTRIBUTES_OF_VERSIONS = setOf(CONTENT_TYPE, LANGUAGE, PROPERTIES)

        /** Near a quota, ZFS makes every write wait for the disk, so many small ones would take minutes. */
        const val WRITE_SIZE = 256 * 1024

        /** ZFS stores a bigger attribute as a hidden file, which it empties and then rewrites. */
        const val MAX_ATOMIC_ATTRIBUTE_SIZE = 32 * 1024

        /** Smaller, because it does the same if all of a file's attributes come to more than 64K. */
        const val MAX_LOCKS_SIZE = 16 * 1024
        const val MAX_BINDINGS_SIZE = 8 * 1024
        const val MAX_ORDER_SIZE = 16 * 1024 // only collections have one, and those have no bindings or redirect

        /** Many clients refuse a longer header. */
        const val MAX_REDIRECT_SIZE = 8 * 1024

        /** Problems with where a copy is going, not with what is being copied. */
        val destinationFaults =
            setOf(Reason.QuotaExceeded, Reason.DiskFull, Reason.InsufficientStorage, Reason.NameTooLong)

        /** Where uploads go if they cannot be next to the file that they are for. */
        val temporaryDirectory: Path = Path.of(System.getProperty("java.io.tmpdir"))
        val PRIVATE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    }
}

/** Where ZFS shows the snapshots of a dataset. */
internal const val SNAPSHOT_DIRECTORY = ".zfs"

/** Whether no resource can have this name. */
internal fun isReserved(name: String): Boolean = name == SNAPSHOT_DIRECTORY || name.startsWith(RESERVED_PREFIX)
