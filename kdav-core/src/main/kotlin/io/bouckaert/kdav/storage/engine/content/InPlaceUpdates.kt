package io.bouckaert.kdav.storage.engine.content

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
    override fun requireRoom(content: FileChannel, target: Entry) {
        val directory = target.path.parent // the target itself may have just been deleted
        // Half, because the space that the content itself takes may not be counted yet.
        if (fileSystem.quota(directory).available / 2 > content.size()) return
        if (!fileSystem.permissions.canChange(directory)) throw StoreException(Reason.DiskFull) // nowhere to try
        hidden.within(directory).use { spare ->
            fileSystem.create(spare.path).use { fileSystem.clone(content, it) }
        }
    }

    override fun replaceContent(content: FileChannel, target: Entry) {
        openFiles.overwriting(target)
        fileSystem.openToWrite(target.path).use { it.truncate(fileSystem.clone(content, it)) }
        ensureNewer(target.path, target.modified) // the kernel clock is coarse, so two quick writes can tie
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
}
