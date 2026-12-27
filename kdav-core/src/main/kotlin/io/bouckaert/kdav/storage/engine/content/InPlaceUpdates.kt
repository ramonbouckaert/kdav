package io.bouckaert.kdav.storage.engine.content

import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.OpenFiles
import io.bouckaert.kdav.storage.engine.operation.changeIfOwner
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.MetadataStore
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.random.Random

/** Overwrites files in place, which keeps the inode and with it hard links, attributes and ACLs. */
internal class InPlaceUpdates(
    private val files: ResourceFiles,
    private val fileSystem: FileSystem,
    private val metadata: MetadataStore,
    private val hidden: HiddenPlaces,
    private val openFiles: OpenFiles,
) : FileUpdates {
    override fun update(copy: Entry, existing: Entry) {
        if (!existing.isDirectory) fileSystem.openToRead(copy.path).use { requireRoom(it, existing) }
        metadata.replacing(existing.path, copy.path) {
            if (!existing.isDirectory) fileSystem.openToRead(copy.path).use { replaceContent(it, existing) }
        }
    }

    /** If space is short, this tries with a spare file. */
    override fun requireRoom(content: FileChannel, target: Entry, offset: Offset?) {
        val directory = target.path.parent // the target itself may have just been deleted
        val quota = fileSystem.quota(directory)
        val start = offset?.of(target.size) ?: 0
        // Zeros between the old end and the content take no space, so a single byte could make a file of exabytes that
        // nobody can read to the end. It cannot get longer than it could if they did take space.
        if (start > maxOf(target.size, quota.available + quota.used)) throw StoreException(Reason.DiskFull)
        val edges = if (offset == null) 0 else 2 * RECORD_SIZE
        // Half, because the space that the content itself takes may not be counted yet.
        if (quota.available / 2 > content.size() + edges) return
        if (!fileSystem.permissions.canChange(directory)) throw StoreException(Reason.DiskFull) // nowhere to try
        hidden.within(directory).use { spare ->
            fileSystem.create(spare.path).use {
                // At the same place, because that decides whether the content can share the space of the upload.
                val length = if (offset == null) fileSystem.clone(content, it) else writePart(content, it, start)
                // What is around the content in its first and last record. ZFS cannot compress this.
                writeAll(Random.nextBytes(edges), it, start + length)
            }
        }
    }

    override fun replaceContent(content: FileChannel, target: Entry, offset: Offset?) {
        if (offset != null && content.size() == 0L) return // the file stays as it is, and so does its time
        val start = offset?.of(target.size) ?: 0
        // Whoever is reading the file gets only what it had at first, so adding to that does not get in the way.
        if (offset == null || start < target.size) openFiles.overwriting(target)
        fileSystem.openToWrite(target.path).use {
            if (offset == null) it.truncate(fileSystem.clone(content, it)) else writePart(content, it, start)
        }
        ensureNewer(target.path, target.modified) // the kernel clock is coarse, so two quick writes can tie
    }

    /**
     * Writes [content] to a part of [sink], and returns its length. Clients that mount a server send a file in many
     * small parts, one after the other. Those are copied, because ZFS would first wait for them to reach the disk.
     */
    private fun writePart(content: FileChannel, sink: FileChannel, start: Long): Long {
        if (content.size() > MAX_COPIED_SIZE) return fileSystem.clone(content, sink, start)
        val bytes = Channels.newInputStream(content).readAllBytes()
        writeAll(bytes, sink, start)
        return bytes.size.toLong()
    }

    /** If the space runs out in the middle, a write only says that it was short. The next one fails with the reason. */
    private fun writeAll(bytes: ByteArray, sink: FileChannel, start: Long) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) sink.write(buffer, start + buffer.position())
    }

    override fun ensureNewer(path: Path, replaced: FileTime) {
        val previous = replaced.toInstant()
        if (files.existing(path).modified.toInstant() <= previous) {
            changeIfOwner { fileSystem.setModified(path, FileTime.from(previous.plusNanos(1000))) }
        }
    }

    override fun setModified(path: Path, time: Instant) {
        val fraction = Random.nextLong(1_000_000_000)
        fileSystem.setModified(path, FileTime.from(time.truncatedTo(ChronoUnit.SECONDS).plusNanos(fraction)))
    }

    private companion object {
        /**
         * ZFS never changes a part of a record, but writes all of it again. So what is around new content in the first
         * and the last one needs room too. A dataset can have larger records than this, but hardly any does.
         */
        const val RECORD_SIZE = 1024 * 1024

        /** Parts up to this size are read into memory. */
        const val MAX_COPIED_SIZE = 1024 * 1024L
    }
}
