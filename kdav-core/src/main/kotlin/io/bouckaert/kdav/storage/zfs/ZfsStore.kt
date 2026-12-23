package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.CONTENT_LANGUAGE
import io.bouckaert.kdav.XmlWriter
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davElement
import io.bouckaert.kdav.isContentLanguage
import io.bouckaert.kdav.parseDocument
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.DeleteFailure
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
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
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import javax.xml.namespace.QName
import kotlin.concurrent.withLock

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
        val names = Files.newDirectoryStream(directory.path).use { entries -> entries.map { it.fileName.toString() } }
        names.sorted().mapNotNull { name ->
            if (isReserved(name)) null else stat(directory.path.resolve(name))?.let { Member(name, resource(it)) }
        }
    }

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
        val upload = target.resolveSibling(UPLOAD_PREFIX + UUID.randomUUID())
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
            FileChannel.open(target.path, WRITE, NOFOLLOW_LINKS).use { sink ->
                val size = source.size()
                var position = 0L
                // transferTo uses copy_file_range, which ZFS turns into a block clone.
                while (position < size) {
                    position += source.transferTo(position, size - position, sink.position(position))
                }
                sink.truncate(size)
            }
        }
        // The kernel clock is coarse. Two quick writes must still get different entity tags.
        val previous = target.modified.toInstant()
        if (Files.getLastModifiedTime(target.path, NOFOLLOW_LINKS).toInstant() <= previous) {
            try {
                Files.setLastModifiedTime(target.path, FileTime.from(previous.plusNanos(1000)))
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
        Files.createDirectory(newMember(path))
    }

    override suspend fun delete(path: ResourcePath, check: (Resource?) -> Unit): List<DeleteFailure> = io {
        if (path.isRoot) throw StoreException(Reason.Forbidden)
        val entry = resolve(path) ?: throw StoreException(Reason.NotFound)
        val failures = mutableListOf<DeleteFailure>()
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
        failures: MutableList<DeleteFailure>,
    ): Boolean = try {
        // Never empty a dataset that is mounted inside this one: its mount point cannot be removed.
        if (entry.device != device) throw StoreException(Reason.Forbidden)
        val empty = !entry.isDirectory || deleteMembers(entry, path, failures)
        if (empty) Files.deleteIfExists(entry.path)
        empty
    } catch (e: IOException) {
        failures += DeleteFailure(path, reasonFor(e))
        false
    } catch (e: StoreException) {
        failures += DeleteFailure(path, e.reason)
        false
    }

    /** Returns whether everything in [directory] is gone. A failure does not stop the rest being deleted. */
    private fun deleteMembers(directory: Entry, path: ResourcePath, failures: MutableList<DeleteFailure>): Boolean =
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

    private inline fun <T> lock(entry: Entry, block: () -> T): T =
        locks[(entry.inode xor entry.device).hashCode().mod(locks.size)].withLock(block)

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

        fun isReserved(name: String) = name == SNAPSHOT_DIRECTORY || name.startsWith(UPLOAD_PREFIX)
    }
}
