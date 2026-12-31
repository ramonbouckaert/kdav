package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import io.bouckaert.kdav.fuse.client.PausedException
import io.bouckaert.kdav.fuse.client.Quota
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.client.isIn
import io.bouckaert.kdav.fuse.client.pathIn
import java.io.IOException
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Everything that a program can do with the files on the server. */
internal class RemoteFiles(
    private val client: WebDavClient,
    private val kernel: KernelView = KernelView(),
    private val blocks: Blocks = Blocks(),
    private val now: () -> Long = System::nanoTime,
) : AutoCloseable {
    private val quotaAhead = QuotaAhead(client, kernel, now)
    private val folders = Folders(client, kernel, now)
    private val filesAhead = FilesAhead(client, kernel, folders, now)

    /** Files by their paths. */
    private val open = HashMap<String, OpenFile>()

    /** Of the files that were opened last. If nobody reads them, they would take much memory together. */
    private val starts = ArrayDeque<Start>()
    private val timer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "late writes").apply { isDaemon = true }
    }

    /** The attributes of what is at [path], for the kernel. */
    fun attributes(path: String): Attributes {
        settle(path)
        return kernel.tell(path) {
            if (path == "/") quotaAhead.askAhead(folders.askWay())
            folders.find(path)
        }
    }

    /** What is in the folder at [path]. This does not wait for it. Whoever has the list has to close it. */
    fun list(path: String): Listing {
        settleIn(path)
        return folders.list(path)
    }

    /**
     * Whether the kernel may have the attributes of this [entry] in the [listing] of a [folder]. They can be older than
     * what it knows, because programs read a list while it arrives, or later. Then the file would go back to how it was
     * before, and look cut off if a program has written to it, even if that has not been sent yet.
     */
    fun isCurrent(folder: String, listing: Listing, entry: Entries.Entry): Boolean {
        val path = pathIn(folder, entry.name)
        // When it is sent, there is a change before there is nothing unsent, so this order misses nothing.
        val hasUnsent = synchronized(open) { open[path] }?.hasUnsent == true
        return listing.isCurrent && !hasUnsent && !kernel.hasNews(path, listing.change, listing.time)
    }

    /** The kernel has got the attributes of this [entry] from the [listing] of a [folder]. */
    fun toldInList(folder: String, listing: Listing, entry: Entries.Entry) {
        // More than that would only take the place of files that are used.
        if (listing.count > MAX_REMEMBERED || entry.name == "." || entry.name == "..") return
        kernel.toldInList(pathIn(folder, entry.name), Found(entry.attributes, listing.time), listing.change)
    }

    /** Opens a file for the thread [caller], and deletes what is in it if [clears]. */
    fun open(
        path: String,
        isWritable: Boolean,
        isAppending: Boolean = false,
        clears: Boolean = false,
        caller: Int = KernelView.UNKNOWN,
    ): Handle {
        if (clears) {
            val handle = add(path, attributes = null, kernel.change, isWritable, isDirect = isAppending)
            return handle.also { orClose(it) { it.file.resize(0) } }
        }
        settle(path)
        val change = kernel.change
        if (!isAppending) kernel.requireTold(path, caller)
        var ahead = if (isWritable) null else filesAhead.open(path)
        var start = ahead
        val opened = kernel.checkOpened(path, needsSize = !isAppending, caller) { told ->
            start = ahead ?: told?.let { startFor(path, it, isWritable) }
            // If this is asked again, that answer was too old.
            ahead = null
            // That does not say whether the file can be executed.
            val attributes = told?.let { start?.await()?.attributes?.copy(isExecutable = it.isExecutable) }
            when {
                attributes != null -> Found(attributes, now())
                isWritable || told == null || !told.isFile || kernel.hasAll(path, told) -> folders.find(path)
                // A list can be a bit too old. If the program then needed another part, it would get an error.
                else -> folders.findAlone(path)
            }
        }
        val attributes = opened.attributes
        if (attributes.isFolder) throw FileException(Failure.IsFolder)
        if (!attributes.isFile) throw FileException(Failure.TooManyLinks)
        // A program that still reads an older version must not get anything of this one from the kernel.
        val isShared = synchronized(open) { open[path] }?.hasReaderOfOther(attributes.etag) ?: false
        start?.let(::remember)
        return add(path, attributes, change, isWritable, isDirect = isAppending || isShared || !opened.isTold, start)
    }

    /** Asks for the start of a file together with its attributes, if the program is going to need it. */
    private fun startFor(path: String, told: Attributes, isWritable: Boolean): Start? {
        // The kernel reads nothing if it still has this version.
        val isNeeded = !isWritable && told.isFile && told.size > 0 && kernel.cached(path) != told.etag
        return if (isNeeded) Start(client, path, told.size, now) else null
    }

    private fun remember(start: Start) = synchronized(starts) {
        starts.addLast(start)
        if (starts.size > MAX_STARTS) starts.removeFirst().forget()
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
            if (e.status != Status.CONDITION_FAILED) throw e
            if (isExclusive) throw FileException(Failure.Exists)
            return open(path, isWritable, isAppending, clears)
        }
        // Now there is a file, also if the rest fails.
        kernel.changed(path)
        val created = attributes.copy(isExecutable = isExecutable && !client.isVanilla && makeExecutable(path))
        kernel.changed(path, created)
        return add(path, created, kernel.change, isWritable, isDirect = isAppending)
    }

    /**
     * Makes the new file at [path] executable, or returns false if the server refuses that. The program can use the
     * file nevertheless, and sees what it has got. If it got an error, there would be a file that it does not know of.
     */
    private fun makeExecutable(path: String): Boolean = try {
        client.setExecutable(path, true)
        true
    } catch (_: StatusException) {
        false
    }

    private fun add(
        path: String,
        attributes: Attributes?,
        change: Long,
        isWritable: Boolean,
        isDirect: Boolean,
        start: Start? = null,
    ): Handle {
        val version = attributes?.etag
        val keepsCache = !isDirect && version != null && version == kernel.cached(path)
        kernel.setCached(path, version.takeUnless { isDirect })
        return synchronized(open) {
            val file = open.getOrPut(path) { OpenFile(path, client, kernel, blocks, timer) }
            Handle(file, version.takeUnless { isWritable }, keepsCache, isDirect, client, kernel, blocks, start)
                .also { file.add(it, attributes, change) }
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
            val isLast = synchronized(open) {
                file.handles -= handle
                file.handles.isEmpty().also { if (it) open.remove(file.path, file) }
            }
            // Nobody would wait for that anymore, so it could come after what another program writes.
            if (isLast) file.forgetUnsent()
        }
    }

    fun resize(path: String, size: Long) = fileAt(path).resize(size)

    /**
     * Sets when the file at [path] was modified, which is now if [time] is null. A vanilla client cannot do that, and
     * then a program has to know. But `touch` also does that with a file that it has just made, which is right already.
     */
    fun setModified(path: String, time: Instant?) {
        if (!client.isVanilla) return fileAt(path).setModified(time ?: Instant.now())
        settle(path)
        if (time != null || !kernel.isJustChanged(path)) throw FileException(Failure.NotPermitted)
    }

    /** What is at [path], also if no program has it open. */
    private fun fileAt(path: String): OpenFile =
        synchronized(open) { open[path] } ?: OpenFile(path, client, kernel, blocks, timer).apply {
            kernel.known(path)?.let(::know)
        }

    /** Without a way to do that, a file stays as it is, like with all permissions that the server does not know. */
    fun setExecutable(path: String, isExecutable: Boolean) {
        if (!client.isVanilla) fileAt(path).setExecutable(isExecutable)
    }

    fun createFolder(path: String) {
        val attributes = try {
            client.createFolder(path)
        } catch (e: StatusException) {
            throw if (e.status == Status.NOT_ALLOWED) FileException(Failure.Exists) else e
        }
        kernel.changed(path, attributes)
        folders.created(path)
    }

    fun createLink(path: String, target: String) {
        val isPossible = try {
            client.createLink(path, target)
        } catch (e: StatusException) {
            throw when {
                // Another computer may have been faster, but the server says the same if the folder is gone.
                e.status == Status.CONFLICT && findOrNull(path) != null -> FileException(Failure.Exists)
                e.status == Status.NOT_IMPLEMENTED -> FileException(Failure.NotPermitted) // as on a disk without links
                else -> e
            }
        }
        if (!isPossible) throw FileException(Failure.NotPermitted)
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
            var modified: Instant? = null
            client.list(path) { name, attributes ->
                if (name.isNotEmpty()) throw FileException(Failure.NotEmpty)
                modified = attributes.modified
            }
            client.deleteFolder(path, modified ?: throw FileException(Failure.NotFolder))
        }
        gone(path)
    }

    private fun gone(path: String) {
        kernel.gone(path)
        folders.gone(path)
    }

    /** Moves something. This replaces a file, or an empty folder if [from] is one too, unless it [keepsOther]. */
    fun move(from: String, to: String, keepsOther: Boolean = false) {
        settleIn(from)
        settle(to)
        folders.await(from)
        val isFolder = kernel.isFolder(from) ?: kernel.find(from) { Found(client.find(from), now()) }.isFolder
        val moved = synchronized(open) { open.values.filter { it.path.isIn(from) } }
        whileUnused(moved.sortedBy { it.path }) { move(from, to, isFolder, keepsOther) }
    }

    /** Does [action] while no program can read or write these [files]. */
    private fun whileUnused(files: List<OpenFile>, action: () -> Unit) {
        val first = files.firstOrNull() ?: return action()
        synchronized(first) { whileUnused(files.drop(1), action) }
    }

    private fun move(from: String, to: String, isFolder: Boolean, keepsOther: Boolean) {
        var date: Instant? = null
        untilUnchanged { attempt ->
            date = null
            // The kernel has just asked for both. If that is not right anymore, or if there is anything but a file, the
            // server refuses the first attempt.
            val other = if (attempt == 0) kernel.known(to)?.takeIf { it.etag != null } else findOrNull(to)
            when {
                other == null -> Unit
                keepsOther -> throw FileException(Failure.Exists)
                other.isFolder -> if (isFolder) deleteFolder(to) else throw FileException(Failure.IsFolder)
                isFolder -> throw FileException(Failure.NotFolder)
                other.etag == null -> client.delete(to)
                else -> date = (kernel.known(from) ?: client.find(from)).modified.takeIf { it <= other.modified }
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
        date?.let { restoreDate(to, it) }
    }

    /**
     * On a disk, a file keeps its date when it is moved. But the server gives it a newer one if it was not newer than
     * the one that it replaces, because the date of a URL must not go back (RFC 4918 section 8.8), unless we say so.
     */
    private fun restoreDate(path: String, date: Instant) = try {
        setModified(path, date)
    } catch (_: IOException) {
        // The file has been moved, and a program that hears of an error would think that it has not.
    }

    private fun findOrNull(path: String): Attributes? = try {
        client.find(path)
    } catch (e: StatusException) {
        if (e.status == Status.NOT_FOUND) null else throw e
    }

    /** Does [action], which looks at something and changes it only if it is still like that, until it is. */
    private fun untilUnchanged(action: (attempt: Int) -> Unit) {
        repeat(TRIES) {
            try {
                return action(it)
            } catch (e: StatusException) {
                if (e.status != Status.CONDITION_FAILED) throw e
            }
        }
        throw FileException(Failure.Busy)
    }

    /** How much room there is. Servers do not have to know that, but programs want to. */
    fun quota(): Quota = quotaAhead.find() ?: Quota(available = 1L shl 50, used = 0)

    private fun settle(path: String) = synchronized(open) { open[path] }?.settle()

    private fun settleIn(folder: String) =
        synchronized(open) { open.values.filter { it.path.isIn(folder) } }.forEach { it.settle() }

    /** Forgets what is too old to be used. Returns whether that has left [Blocks] to Java. */
    fun forgetOld(): Boolean {
        synchronized(starts) {
            starts.removeIf { start -> (!start.isCurrent).also { isOld -> if (isOld) start.forget() } }
        }
        filesAhead.forgetOld()
        folders.forgetOld()
        synchronized(open) { open.values.flatMap { it.handles } }.forEach { it.forgetOld() }
        return blocks.forgetUnneeded()
    }

    /** From now on, this gives memory back while it is not needed. */
    fun keepSmall() {
        timer.scheduleWithFixedDelay(Housekeeping(this)::run, PERIOD, PERIOD, TimeUnit.SECONDS)
    }

    /** Sends everything that has been written, unless this computer is going to sleep. */
    fun settle() = try {
        settleIn("/")
    } catch (_: PausedException) {
        // There is nothing that could be sent now.
    }

    override fun close() {
        settle()
        timer.shutdownNow()
    }

    private companion object {
        const val TRIES = 4

        const val MAX_STARTS = 16

        /** Of [keepSmall], in seconds. */
        const val PERIOD = 10L

        /** For how many files of a folder it is remembered what the kernel knows about them. */
        const val MAX_REMEMBERED = 1000
    }
}
