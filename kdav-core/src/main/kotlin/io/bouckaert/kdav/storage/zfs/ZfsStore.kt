package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.CONTENT_LANGUAGE
import io.bouckaert.kdav.XmlWriter
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davElement
import io.bouckaert.kdav.isContentLanguage
import io.bouckaert.kdav.parseDocument
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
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
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import javax.xml.namespace.QName

/**
 * Serves a directory on a ZFS dataset. Collections are directories and other resources are regular
 * files. Symlinks and special files are not served, so nothing outside [root] is reachable.
 */
public class ZfsStore(
    root: Path,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ResourceStore {
    private val root: Path = root.toRealPath()

    /** Striped by inode, so all hard links to a file share a lock. */
    private val locks = Array(64) { ReentrantLock() }

    init {
        require(Files.isDirectory(this.root)) { "$root is not a directory" }
        val type = Files.getFileStore(this.root).type()
        require(type == "zfs") { "$root is on $type, not ZFS" }
    }

    override suspend fun find(path: ResourcePath): Resource? = io { resolve(path)?.let { resource(it) } }

    override suspend fun members(path: ResourcePath): List<Member> = io {
        val directory = resolve(path) ?: throw StoreException(Reason.NotFound)
        membersOf(directory).map { Member(it.name, resource(it)) }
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
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult = io {
        val target = newMember(path)
        // In the target's own directory, so that it inherits the right default ACL and can be linked.
        val upload = temporarySibling(target)
        try {
            FileChannel.open(upload, CREATE_NEW, WRITE).use { write(it) }
            commit(Upload(upload, contentType, properties), target, check)
        } finally {
            Files.deleteIfExists(upload)
        }
    }

    /** A finished upload and the metadata to record with it. */
    private class Upload(val path: Path, val contentType: String?, val properties: Map<QName, Element>)

    private fun commit(upload: Upload, target: Path, check: (Resource?) -> Unit): PutResult {
        while (true) {
            val existing = stat(target)
            val result = if (existing == null) create(upload, target, check) else overwrite(upload, existing, check)
            if (result != null) return result
        }
    }

    /** Returns null if something else has just taken the name. */
    private fun create(upload: Upload, target: Path, check: (Resource?) -> Unit): PutResult? {
        lock(statExisting(target.parent)) {
            check(null)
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
        return lock(existing) {
            val current = stat(existing.path)
            if (current == null || !current.isSameFile(existing)) {
                null
            } else {
                check(resource(current))
                writeAttributes(current.path, upload)
                replaceContent(upload.path, current)
                PutResult(false, resource(statExisting(current.path)))
            }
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

    override suspend fun updateProperties(path: ResourcePath, update: (Resource) -> Map<QName, Element>): Unit = io {
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        lock(entry) {
            val current = statExisting(entry.path)
            if (!current.isSameFile(entry)) throw StoreException(Reason.NotFound)
            properties(readAttributes(current.path)) // fails if they are damaged, rather than overwriting them
            writeProperties(current.path, update(resource(current)))
        }
    }

    override suspend fun createCollection(path: ResourcePath): Unit = io {
        if (path.isRoot) throw StoreException(Reason.AlreadyExists)
        val target = newMember(path)
        lock(statExisting(target.parent)) { Files.createDirectory(target) }
    }

    override suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = io {
        val source = resolve(from) ?: throw StoreException(Reason.NotFound)
        val target = transferTarget(from, to)
        val existing = stat(target)
        if (existing?.isSameFile(source) == true) throw StoreException(Reason.Forbidden)
        // Checked again when the copy is complete. Checking now saves a pointless copy.
        check(resource(source), existing?.let { resource(it) })

        // A hidden copy, so that nobody sees half of it. Copying a collection into itself skips it.
        val copy = temporarySibling(target)
        try {
            val failures = mutableListOf<ResourceFailure>()
            copyTree(source, from, copy, to, recurse, failures)
            val result = rename(copy, target, to) { _, replaced ->
                check(resource(statExisting(source.path)), replaced?.let { resource(it) })
            }
            if (result.failures.isEmpty()) TransferResult(result.created, failures) else result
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
            val isDestination = reason == Reason.InsufficientStorage || reason == Reason.NameTooLong
            failures += ResourceFailure((if (isDestination) to else from) / member.name, member.isDirectory, reason)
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
        for (name in from.list()) to.write(name, ByteBuffer.wrap(from.readBytes(name)))
    }

    private fun discard(temporary: Path) {
        stat(temporary)?.let { deleteTree(it, ResourcePath(emptyList()), it.device, mutableListOf()) }
    }

    override suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = io {
        val source = resolve(from) ?: throw StoreException(Reason.NotFound)
        if (to.isWithin(from)) throw StoreException(Reason.Forbidden)
        rename(source.path, transferTarget(from, to), to) { current, replaced ->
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
     * deleted first, and if that fails nothing is renamed.
     */
    private fun rename(
        source: Path,
        target: Path,
        path: ResourcePath,
        check: (source: Entry, replaced: Entry?) -> Unit,
    ): TransferResult = lockForRename(source, target) { rename ->
        val replaced = rename.replaced
        check(rename.source, replaced)
        requirePossible(rename, target)
        val replacesFile = replaced != null && !replaced.isDirectory && !rename.source.isDirectory
        val failures = mutableListOf<ResourceFailure>()
        if (replaced != null && !replacesFile) deleteTree(replaced, path, rename.parent.device, failures)
        if (failures.isEmpty()) {
            Files.move(source, target, ATOMIC_MOVE)
            if (replaced != null && replacesFile) ensureNewer(target, replaced.modified)
        }
        TransferResult(replaced == null, failures)
    }

    /** Finds likely failures before anything is deleted to make way for the source. */
    private fun requirePossible(rename: Rename, target: Path) {
        val source = rename.source
        val isForbidden = when (val replaced = rename.replaced) {
            null -> Files.exists(target, NOFOLLOW_LINKS) // a symlink or special file
            else -> replaced.isSameFile(source) // two hard links to one file, which a rename would leave alone
        }
        if (isForbidden || !Files.isWritable(source.path.parent)) throw StoreException(Reason.Forbidden)
        if (source.device != rename.parent.device) throw StoreException(Reason.DifferentDataset)
        if (source.isDirectory && (!Files.isWritable(source.path) || containsMount(source.path))) {
            throw StoreException(Reason.Forbidden)
        }
    }

    /** Whether a dataset is mounted beneath [directory]. A rename would move it only until it is next mounted. */
    private fun containsMount(directory: Path): Boolean =
        Files.readAllLines(Path.of("/proc/self/mountinfo")).any { line ->
            val mountPoint = line.split(' ')[4].replace(octalEscape) { it.groupValues[1].toInt(8).toChar().toString() }
            mountPoint.startsWith("$directory/")
        }

    /** The current state of everything that a rename affects. */
    private class Rename(val source: Entry, val replaced: Entry?, val parent: Entry) {
        val entries = listOfNotNull(source, replaced, parent)

        fun hasSameFiles(other: Rename) =
            entries.size == other.entries.size && entries.zip(other.entries).all { (a, b) -> a.isSameFile(b) }
    }

    private fun statForRename(source: Path, target: Path) =
        Rename(statExisting(source), stat(target), statExisting(target.parent))

    private inline fun <T> lockForRename(source: Path, target: Path, block: (Rename) -> T): T {
        while (true) {
            val found = statForRename(source, target)
            lock(found.entries) {
                val locked = statForRename(source, target)
                if (locked.hasSameFiles(found)) return block(locked)
            }
        }
    }

    override suspend fun delete(path: ResourcePath, check: (Resource?) -> Unit): List<ResourceFailure> = io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        val failures = mutableListOf<ResourceFailure>()
        lock(entry) {
            val current = statExisting(entry.path)
            check(resource(current))
            val parent = statExisting(entry.path.parent)
            deleteTree(current, path, parent.device, failures)
        }
        failures
    }

    /** Returns whether [entry] is gone. A directory is kept if anything in it could not be deleted. */
    private fun deleteTree(
        entry: Entry,
        path: ResourcePath,
        device: Long,
        failures: MutableList<ResourceFailure>,
    ): Boolean = try {
        // Never empty a dataset that is mounted inside this one: its mount point cannot be removed.
        if (entry.device != device) throw StoreException(Reason.Forbidden)
        val empty = !entry.isDirectory || deleteMembers(entry, path, failures)
        if (empty) Files.deleteIfExists(entry.path)
        empty
    } catch (e: IOException) {
        failures += ResourceFailure(path, entry.isDirectory, reasonFor(e))
        false
    } catch (e: StoreException) {
        failures += ResourceFailure(path, entry.isDirectory, e.reason)
        false
    }

    /** Returns whether everything in [directory] is gone. A failure does not stop the rest being deleted. */
    private fun deleteMembers(directory: Entry, path: ResourcePath, failures: MutableList<ResourceFailure>): Boolean =
        Files.newDirectoryStream(directory.path).use { it.toList() }
            .filter { it.fileName.toString() != SNAPSHOT_DIRECTORY } // removing entries in here destroys snapshots
            .map { child ->
                val entry = stat(child)
                if (entry == null) {
                    Files.deleteIfExists(child) // a symlink or special file
                    true
                } else {
                    deleteTree(entry, path / child.fileName.toString(), directory.device, failures)
                }
            }
            .all { it }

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

    private fun temporarySibling(target: Path): Path = target.resolveSibling(UPLOAD_PREFIX + UUID.randomUUID())

    private fun resource(entry: Entry): Resource {
        val attributes = try {
            readAttributes(entry.path)
        } catch (_: FileSystemException) {
            emptyMap() // unreadable, or just deleted: the resource itself can still be listed
        }
        val modified = entry.modified.toInstant()
        return Resource(
            isCollection = entry.isDirectory,
            created = entry.created.toInstant(),
            modified = modified,
            length = if (entry.isDirectory) 0 else entry.size,
            etag = if (entry.isDirectory) null else
                "\"%x-%x-%x.%x\"".format(entry.inode, entry.size, modified.epochSecond, modified.nano),
            contentType = attributes[CONTENT_TYPE]?.decodeToString(),
            // One damaged attribute must not make a whole collection unlistable.
            properties = lazy { runCatching { properties(attributes) }.getOrDefault(emptyMap()) },
        )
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

    private inline fun <T> lock(entry: Entry, block: () -> T): T = lock(listOf(entry), block)

    /** Never call this with a lock already held: always taking them in the same order prevents deadlock. */
    private inline fun <T> lock(entries: List<Entry>, block: () -> T): T {
        val stripes = entries.map { (it.inode xor it.device).hashCode().mod(locks.size) }.distinct().sorted()
        stripes.forEach { locks[it].lock() }
        try {
            return block()
        } finally {
            stripes.forEach { locks[it].unlock() }
        }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(dispatcher) { translate { block() } }

    private inline fun <T> translate(block: () -> T): T = try {
        block()
    } catch (e: FileSystemException) {
        throw StoreException(reasonFor(e), e)
    } catch (e: IOException) {
        // Channels report a full disk as a plain IOException. Anything else is not ours to interpret.
        if (reasonFor(e) != Reason.InsufficientStorage) throw e
        throw StoreException(Reason.InsufficientStorage, e)
    }

    /** Java does not expose errno, so some cases can only be told apart by message. */
    private fun reasonFor(e: IOException): Reason {
        val message = (e as? FileSystemException)?.reason ?: e.message.orEmpty()
        return when {
            e is NoSuchFileException -> Reason.NotFound
            e is FileAlreadyExistsException -> Reason.AlreadyExists
            e is AccessDeniedException -> Reason.Forbidden
            "No space left" in message || "quota exceeded" in message -> Reason.InsufficientStorage
            "Argument list too long" in message -> Reason.InsufficientStorage // an attribute over 64K
            "name too long" in message -> Reason.NameTooLong
            else -> Reason.Forbidden
        }
    }

    private companion object {
        const val UPLOAD_PREFIX = ".kdav-upload-"
        const val SNAPSHOT_DIRECTORY = ".zfs"
        const val ATTRIBUTES = "unix:isDirectory,isRegularFile,dev,ino,size,lastModifiedTime,creationTime"

        // Extended attributes, in Linux's "user." namespace. The first two are freedesktop.org conventions.
        const val CONTENT_TYPE = "mime_type"
        const val LANGUAGE = "xdg.language"
        const val PROPERTIES = "kdav.properties"
        val ATTRIBUTES_READ = setOf(CONTENT_TYPE, LANGUAGE, PROPERTIES)

        /** ZFS stores a bigger attribute as a hidden file, which it empties and then rewrites. */
        const val MAX_ATOMIC_ATTRIBUTE_SIZE = 32 * 1024

        val octalEscape = Regex("""\\(\d{3})""")

        fun isReserved(name: String) = name == SNAPSHOT_DIRECTORY || name.startsWith(UPLOAD_PREFIX)
    }
}
