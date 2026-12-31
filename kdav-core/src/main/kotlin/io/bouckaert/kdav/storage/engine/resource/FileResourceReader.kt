package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Part
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceReader
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.OpenFiles
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenListing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.milliseconds

internal class FileResourceReader(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val openFiles: OpenFiles,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val ordering: MemberOrdering,
) : ResourceReader {
    /** A collection whose members are being read, with the locks that they have [inherited] from it. */
    private class OpenCollection(
        val directory: Entry,
        val isOrdered: Boolean,
        val inherited: List<Lock>,
        val listing: OpenListing,
    )

    override suspend fun find(path: ResourcePath): Resource? =
        session.io { files.find(path)?.let { describer.describe(it) } }

    override suspend fun members(path: ResourcePath): List<Member> = session.io {
        val directory = files.existing(path)
        paths.require(directory, Privilege.ReadProperties)
        membersOf(directory, locks.passedOnBy(directory))
    }

    private fun membersOf(directory: Entry, inherited: List<Lock>): List<Member> =
        ordering.membersOf(directory).map { Member(it.name, describer.describeMember(it, inherited)) }
            .also { requireComplete(directory) }

    override suspend fun membersInParts(path: ResourcePath, use: suspend (parts: Flow<Part<Member>>) -> Unit) {
        session.whileOpen(
            open = {
                val directory = files.existing(path)
                paths.require(directory, Privilege.ReadProperties)
                val isOrdered = ordering.isOrdered(directory)
                val inherited = locks.passedOnBy(directory)
                // The listing is last, because nothing would close it if something failed after it.
                OpenCollection(directory, isOrdered, inherited, files.read(directory))
            },
            close = { it.listing.close() },
        ) { collection ->
            use(
                flow {
                    do {
                        val part = session.io { nextPart(collection) }
                        emit(part)
                    } while (!part.isLast)
                    // Otherwise, reading and sending would take turns, which takes as long as both together. On many
                    // computers it is even more, because the processor is slower for threads that often wait.
                }.buffer(1),
            )
        }
    }

    /**
     * Fails if the [directory] is not where its members have just been looked for. After it has been moved, none of
     * them can be found, as if they had been deleted.
     */
    private fun requireComplete(directory: Entry) {
        files.present(directory)
    }

    /**
     * As many members as can be found quickly, so that a slow disk does not hold up the first ones. If they have an
     * order, only all of them together can be put into that.
     */
    private fun nextPart(collection: OpenCollection): Part<Member> {
        if (collection.isOrdered) return Part(membersOf(collection.directory, collection.inherited), isLast = true)
        val end = System.nanoTime() + PART_TIME.inWholeNanoseconds
        val members = mutableListOf<Member>()
        var isLast = false
        do {
            val entry = files.nextMember(collection.listing)
            if (entry == null) isLast = true
            else members += Member(entry.name, describer.describeMember(entry, collection.inherited))
        } while (!isLast && members.size < PART_SIZE && System.nanoTime() < end)
        requireComplete(collection.directory)
        return Part(members, isLast)
    }

    override suspend fun open(path: ResourcePath): Content =
        session.open(close = { it.stream.close() }) { openFile(path) }

    private fun openFile(path: ResourcePath): Content {
        while (true) {
            // Held so that an overwrite cannot fall between opening the file and reading the metadata.
            coordinator.hold(path) { found -> openIfThere(found)?.let { return it } }
        }
    }

    /** Null if another program has just put something else in the place of the file that was [found]. */
    private fun openIfThere(found: Entry): Content? {
        if (found.isDirectory) throw StoreException(Reason.IsCollection)
        paths.require(found, Privilege.ReadContent)
        val look = { fileSystem.asUser { fileSystem.entry(found.path) }?.takeIf { it.isSameFile(found) } }
        val channel = fileSystem.openToRead(found.path)
        var content: Content? = null
        try {
            val start = openFiles.startOf(channel)
            // Another program may also have changed it since it was found.
            content = look()?.let { Content(describer.describe(it), openFiles.reading(it, channel, start, look)) }
            return content
        } finally {
            if (content == null) channel.close()
        }
    }

    private companion object {
        const val PART_SIZE = 500
        val PART_TIME = 100.milliseconds
    }
}
