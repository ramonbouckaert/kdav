package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.Quota
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import java.time.Instant
import java.util.concurrent.Executors

/** Everything that a program can do with the files on the server. */
internal class RemoteFiles(
    private val client: WebDavClient,
    private val kernel: KernelView = KernelView(),
    private val blocks: Blocks = Blocks(),
    private val folders: FoldersAhead = FoldersAhead(client),
) : AutoCloseable {
    /** Files by their paths. */
    private val open = HashMap<String, OpenFile>()
    private val timer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "late writes").apply { isDaemon = true }
    }

    /** The attributes of what is at [path], for the kernel. */
    fun attributes(path: String): Attributes {
        settle(path)
        return kernel.tell(path) { folders.find(path) }
    }

    fun list(path: String): Listing {
        settleIn(path)
        val listing = Listing()
        listing.add(".", Attributes(isFolder = true))
        listing.add("..", Attributes(isFolder = true))
        client.list(path, listing::add)
        return listing
    }

    /** Opens a file, and deletes what is in it if [clears]. */
    fun open(path: String, isWritable: Boolean, isAppending: Boolean = false, clears: Boolean = false): Handle {
        if (clears) {
            val handle = add(path, version = null, isWritable, isDirect = isAppending)
            return handle.also { orClose(it) { it.file.resize(0) } }
        }
        settle(path)
        val attributes = kernel.checkOpened(path) { client.find(path) }
        if (attributes.isFolder) throw FileException(Failure.IsFolder)
        if (!attributes.isFile) throw FileException(Failure.TooManyLinks)
        // A program that still reads an older version must not get anything of this one from the kernel.
        val isShared = synchronized(open) { open[path] }?.hasReaderOfOther(attributes.etag) ?: false
        return add(path, attributes.etag, isWritable, isDirect = isAppending || isShared)
    }

    /** Creates a file and opens it. If there is one, it is opened, unless this [isExclusive]. */
    fun create(
        path: String,
        isExecutable: Boolean,
        isExclusive: Boolean,
        isWritable: Boolean,
        isAppending: Boolean = false,
        clears: Boolean = false,
    ): Handle {
        val attributes = try {
            client.create(path)
        } catch (e: StatusException) {
            if (e.status != CONDITION_FAILED) throw e
            if (isExclusive) throw FileException(Failure.Exists)
            return open(path, isWritable, isAppending, clears)
        }
        if (isExecutable) client.setExecutable(path, true)
        kernel.changed(path, attributes.copy(isExecutable = isExecutable))
        folders.changed(path)
        return add(path, attributes.etag, isWritable, isDirect = isAppending)
    }

    private fun add(path: String, version: String?, isWritable: Boolean, isDirect: Boolean): Handle {
        val keepsCache = !isDirect && version != null && version == kernel.cached(path)
        kernel.setCached(path, version.takeUnless { isDirect })
        return synchronized(open) {
            val file = open.getOrPut(path) { OpenFile(path, client, kernel, blocks, timer) }
            if (version != null) file.etag = version
            Handle(file, version.takeUnless { isWritable }, keepsCache, isDirect, client, kernel, blocks)
                .also { file.handles += it }
        }
    }

    private inline fun orClose(handle: Handle, action: () -> Unit) = try {
        action()
    } catch (e: Throwable) {
        close(handle)
        throw e
    }

    /** Fails if something that was written is lost. */
    fun close(handle: Handle) {
        val file = handle.file
        handle.close()
        try {
            file.flush()
        } finally {
            synchronized(open) {
                file.handles -= handle
                if (file.handles.isEmpty()) open.remove(file.path, file)
            }
        }
    }

    fun resize(path: String, size: Long) = fileAt(path).resize(size)

    fun setModified(path: String, time: Instant) = fileAt(path).setModified(time)

    /** What is at [path], also if no program has it open. */
    private fun fileAt(path: String): OpenFile =
        synchronized(open) { open[path] } ?: OpenFile(path, client, kernel, blocks, timer)

    fun setExecutable(path: String, isExecutable: Boolean) {
        client.setExecutable(path, isExecutable)
        kernel.changed(path)
    }

    fun createFolder(path: String) {
        val attributes = try {
            client.createFolder(path)
        } catch (e: StatusException) {
            throw if (e.status == NOT_ALLOWED) FileException(Failure.Exists) else e
        }
        kernel.changed(path, attributes)
        folders.changed(path)
        folders.used(path)
    }

    fun createLink(path: String, target: String) {
        if (!client.createLink(path, target)) throw FileException(Failure.NotPermitted)
        gone(path) // what was known about it, which is that there was nothing
    }

    /** Deletes a file or a link. */
    fun delete(path: String) {
        client.delete(path)
        gone(path)
    }

    /** Deletes a folder if there is nothing in it. */
    fun deleteFolder(path: String) {
        untilUnchanged {
            val folder = client.list(path) { _, _ -> throw FileException(Failure.NotEmpty) }
                ?: throw FileException(Failure.NotFolder)
            client.deleteFolder(path, folder.modified)
        }
        gone(path)
    }

    private fun gone(path: String) {
        kernel.gone(path)
        folders.changed(path)
    }

    /** Moves something. This replaces a file, or an empty folder if [from] is one too, unless it [keepsOther]. */
    fun move(from: String, to: String, keepsOther: Boolean = false) {
        settleIn(from)
        settle(to)
        val isFolder = kernel.isFolder(from) ?: kernel.find(from) { client.find(from) }.isFolder
        untilUnchanged { attempt ->
            // The kernel has just asked for both. If that is not right anymore, or if there is anything but a file, the
            // server refuses the first attempt.
            val other = if (attempt == 0) kernel.known(to)?.takeIf { it.etag != null } else findOrNull(to)
            when {
                other == null -> Unit
                keepsOther -> throw FileException(Failure.Exists)
                other.isFolder -> if (isFolder) deleteFolder(to) else throw FileException(Failure.IsFolder)
                isFolder -> throw FileException(Failure.NotFolder)
                other.etag == null -> client.delete(to)
            }
            client.move(from, to, isFolder, replaced = other?.etag)
        }
        gone(from)
        gone(to)
        synchronized(open) {
            for (file in open.values.filter { it.path.isIn(from) }) {
                open.remove(file.path)
                file.path = to + file.path.removePrefix(from)
                open[file.path] = file
            }
        }
    }

    private fun findOrNull(path: String): Attributes? = try {
        client.find(path)
    } catch (e: StatusException) {
        if (e.status == NOT_FOUND) null else throw e
    }

    /** Does [action], which looks at something and changes it only if it is still like that, until it is. */
    private fun untilUnchanged(action: (attempt: Int) -> Unit) {
        repeat(TRIES) {
            try {
                return action(it)
            } catch (e: StatusException) {
                if (e.status != CONDITION_FAILED) throw e
            }
        }
        throw FileException(Failure.Busy)
    }

    /** How much room there is. Servers do not have to know that, but programs want to. */
    fun quota(): Quota = client.quota() ?: Quota(available = 1L shl 50, used = 0)

    private fun settle(path: String) = synchronized(open) { open[path] }?.settle()

    private fun settleIn(folder: String) =
        synchronized(open) { open.values.filter { it.path.isIn(folder.trimEnd('/')) } }.forEach { it.settle() }

    /** Sends everything that has been written. */
    fun settle() = settleIn("/")

    override fun close() {
        settle()
        timer.shutdownNow()
    }

    private companion object {
        const val TRIES = 4
        const val NOT_FOUND = 404
        const val NOT_ALLOWED = 405
        const val CONDITION_FAILED = 412
    }
}
