package io.bouckaert.kdav.fuse.mount

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Place
import io.bouckaert.kdav.fuse.file.Failure
import io.bouckaert.kdav.fuse.file.FileException
import io.bouckaert.kdav.fuse.file.Handle
import io.bouckaert.kdav.fuse.file.Listing
import io.bouckaert.kdav.fuse.file.RemoteFiles
import org.cryptomator.jfuse.api.DirFiller
import org.cryptomator.jfuse.api.Errno
import org.cryptomator.jfuse.api.FileInfo
import org.cryptomator.jfuse.api.FuseConfig
import org.cryptomator.jfuse.api.FuseConnInfo
import org.cryptomator.jfuse.api.FuseOperations
import org.cryptomator.jfuse.api.FuseOperations.Operation
import org.cryptomator.jfuse.api.Stat
import org.cryptomator.jfuse.api.Statvfs
import org.cryptomator.jfuse.api.TimeSpec
import java.nio.ByteBuffer
import java.time.Instant

/** Answers what the kernel asks, with what [files] can do. */
internal class KdavOperations(
    private val errno: Errno,
    private val files: RemoteFiles,
    private val identity: Identity,
    private val log: Log,
    /** Says which thread the kernel is asking for. */
    private val caller: () -> Int,
) : FuseOperations {
    private val handles = Table<Handle>()
    private val listings = Table<OpenFolder>()

    /** A folder that a program has open. What is in it is asked for when the program reads it from the start. */
    private class OpenFolder {
        /** There is only one at a time, because each can be large. */
        var listing: Listing? = null
            set(next) {
                field?.close()
                field = next
            }
    }

    override fun errno() = errno

    // Whatever is not here, the kernel does itself, like locks, or tells programs that it does not exist.
    override fun supportedOperations(): Set<Operation> = setOf(
        Operation.CHMOD, Operation.CHOWN, Operation.CREATE, Operation.FLUSH, Operation.FSYNC, Operation.GET_ATTR,
        Operation.INIT, Operation.MKDIR, Operation.OPEN, Operation.OPEN_DIR, Operation.READ, Operation.READLINK,
        Operation.READ_DIR, Operation.RELEASE, Operation.RELEASE_DIR, Operation.RENAME, Operation.RMDIR,
        Operation.STATFS, Operation.SYMLINK, Operation.TRUNCATE, Operation.UNLINK, Operation.UTIMENS, Operation.WRITE,
    )

    /**
     * The kernel gets the attributes of all files with the names. By default, it wants them only at the start of a
     * folder, unless it guesses that a program uses them. For `ls -l`, that guess can be wrong, and then it asks for
     * each file on its own.
     */
    override fun init(conn: FuseConnInfo, cfg: FuseConfig?) = try {
        conn.unsetFeatureFlag(FuseConnInfo.FUSE_CAP_READDIRPLUS_AUTO.toLong())
    } catch (_: UnsupportedOperationException) {
        // This is how it was before libfuse 3.17.
        conn.setWant(conn.want() and FuseConnInfo.FUSE_CAP_READDIRPLUS_AUTO.inv())
    }

    override fun getattr(path: String, stat: Stat, fi: FileInfo?) = answer(path) { stat.set(files.attributes(path)) }

    override fun readlink(path: String, buf: ByteBuffer, len: Long) = answer(path) {
        val target = files.attributes(path).target ?: throw FileException(Failure.InvalidArgument)
        val bytes = target.toByteArray()
        // It ends with a zero. If there is not enough room, it is cut off.
        buf.put(bytes, 0, minOf(bytes.size, buf.remaining() - 1)).put(0)
    }

    override fun mkdir(path: String, mode: Int) = answer(path) { files.createFolder(path) }

    override fun unlink(path: String) = answer(path) { files.delete(path) }

    override fun rmdir(path: String) = answer(path) { files.deleteFolder(path) }

    /** jFUSE has other names for these, but calls this with what libfuse says, which is where the link leads first. */
    @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
    override fun symlink(target: String, path: String) = answer(path) {
        check(target)
        files.createLink(path, target)
    }

    override fun rename(oldpath: String, newpath: String, flags: Int) = answer(oldpath) {
        check(newpath)
        if (flags and RENAME_NOREPLACE.inv() != 0) throw FileException(Failure.InvalidArgument)
        files.move(oldpath, newpath, keepsOther = flags != 0)
    }

    /**
     * The server only knows whether a file can be executed. Everything else stays as it is, like when a file is made.
     * If that were an error, programs like rsync would not work, which first make a file that is only for themselves.
     */
    override fun chmod(path: String, mode: Int, fi: FileInfo?) = answer(path) {
        val attributes = files.attributes(path)
        val isExecutable = mode and EXECUTABLE != 0
        if (attributes.isFile && attributes.isExecutable != isExecutable) files.setExecutable(path, isExecutable)
    }

    override fun chown(path: String, uid: Int, gid: Int, fi: FileInfo?) = answer(path) {
        if (uid !in setOf(UNCHANGED, identity.uid) || gid !in setOf(UNCHANGED, identity.gid)) {
            throw FileException(Failure.NotPermitted)
        }
    }

    override fun truncate(path: String, size: Long, fi: FileInfo?) = answer(path) { files.resize(path, size) }

    /** Nothing remembers when a file was read. */
    override fun utimens(path: String, atime: TimeSpec, mtime: TimeSpec, fi: FileInfo?) = answer(path) {
        if (!mtime.isUtimeOmit) files.setModified(path, if (mtime.isUtimeNow) Instant.now() else mtime.get())
    }

    override fun open(path: String, fi: FileInfo) = answer(path) {
        val flags = fi.flags
        val isAppending = flags has O_APPEND
        fi.set(files.open(path, isWritable = flags.canWrite, isAppending, clears = flags has O_TRUNC, caller()))
    }

    override fun create(path: String, mode: Int, fi: FileInfo) = answer(path) {
        val flags = fi.flags
        val handle = files.create(
            path,
            isExecutable = mode and EXECUTABLE != 0,
            isExclusive = flags has O_EXCL,
            isWritable = flags.canWrite,
            isAppending = flags has O_APPEND,
            clears = flags has O_TRUNC,
        )
        fi.set(handle)
    }

    private fun FileInfo.set(handle: Handle) {
        fh = handles.add(handle)
        setCaching(handle.isDirect, handle.keepsCache)
    }

    override fun read(path: String, buf: ByteBuffer, count: Long, offset: Long, fi: FileInfo) =
        answerWithNumber(path) { handles[fi.fh].read(buf, offset) }

    override fun write(
        path: String,
        buf: ByteBuffer,
        count: Long,
        offset: Long,
        fi: FileInfo,
    ) = answerWithNumber(path) {
        val isAtEnd = fi.flags has O_APPEND && !fi.isWritePage
        handles[fi.fh].write(buf, if (isAtEnd) Place.End else Place.At(offset))
        count.toInt()
    }

    override fun flush(path: String, fi: FileInfo) = answer(path) { handles[fi.fh].file.flush() }

    override fun fsync(path: String, datasync: Int, fi: FileInfo) = flush(path, fi)

    /** If this fails, only the log says so. The kernel does not tell the program anymore. */
    override fun release(path: String, fi: FileInfo) = answer(path) { files.close(handles.remove(fi.fh)) }

    override fun opendir(path: String, fi: FileInfo) = answer(path) { fi.fh = listings.add(OpenFolder()) }

    override fun readdir(path: String, filler: DirFiller, offset: Long, fi: FileInfo, flags: Int) = answer(path) {
        val folder = listings[fi.fh]
        if (offset == 0L) folder.listing = files.list(path)
        val listing = folder.listing ?: return@answer
        // Only then does the kernel want to know more than names, and gets all that `ls -l` needs without asking again.
        val wantsAttributes = flags has FuseOperations.FUSE_READDIR_PLUS
        listing.forEachFrom(offset) { entry ->
            // Without them, it goes on with what it knows about the file, or asks.
            val getsAttributes = wantsAttributes && files.isCurrent(path, listing, entry)
            val plus = if (getsAttributes) DirFiller.FUSE_FILL_DIR_PLUS else 0
            (filler.fill(entry.name, { it.set(entry.attributes) }, entry.next, plus) == 0).also { isTaken ->
                if (isTaken && getsAttributes) files.toldInList(path, listing, entry)
            }
        }
    }

    override fun releasedir(path: String?, fi: FileInfo): Int {
        listings.remove(fi.fh).listing = null
        return 0
    }

    override fun statfs(path: String, statvfs: Statvfs) = answer(path) {
        val quota = files.quota()
        statvfs.bsize = BLOCK
        statvfs.frsize = BLOCK
        statvfs.blocks = (quota.available + quota.used) / BLOCK
        statvfs.bfree = quota.available / BLOCK
        statvfs.bavail = quota.available / BLOCK
        statvfs.nameMax = MAX_NAME
    }

    private fun Stat.set(attributes: Attributes) {
        mode = attributes.permissions or when {
            attributes.isFolder -> Stat.S_IFDIR
            attributes.isFile -> Stat.S_IFREG
            else -> Stat.S_IFLNK
        }
        setNLink(1)
        uid = identity.uid
        gid = identity.gid
        size = attributes.size
        setRoom(attributes.size)
        aTime().set(attributes.modified)
        mTime().set(attributes.modified)
        cTime().set(attributes.modified)
    }

    private val Attributes.permissions: Int
        get() = when {
            !isFolder && !isFile -> ANYTHING
            isFolder || isExecutable -> ANYTHING and identity.umask.inv()
            else -> READ_WRITE and identity.umask.inv()
        }

    /** Does [action] for what is at [path], and says how that went in the way of FUSE. */
    private inline fun answer(path: String, action: () -> Unit): Int = answerWithNumber(path) {
        action()
        0
    }

    private inline fun answerWithNumber(path: String, action: () -> Int): Int = try {
        check(path)
        action()
    } catch (e: Throwable) {
        val failure = Failure.of(e)
        if (failure == Failure.InputOutput || failure == Failure.TimedOut) log.failed(path, e)
        -failure.number
    }

    private fun check(path: String) {
        // jFUSE puts this in place of what is not UTF-8. Several names would be the same then.
        if ('\uFFFD' in path) throw FileException(Failure.IllegalSequence)
    }

    private infix fun Int.has(flag: Int) = this and flag != 0

    private val Int.canWrite get() = this has O_ACCMODE

    private companion object {
        const val O_ACCMODE = 3
        const val O_EXCL = 0x80
        const val O_TRUNC = 0x200
        const val O_APPEND = 0x400
        const val RENAME_NOREPLACE = 1

        const val ANYTHING = 0x1ff
        const val READ_WRITE = 0x1b6
        const val EXECUTABLE = 0x49

        /** For a user or group. */
        const val UNCHANGED = -1

        /** In bytes. */
        const val BLOCK = 4096L
        const val MAX_NAME = 255L
    }
}
