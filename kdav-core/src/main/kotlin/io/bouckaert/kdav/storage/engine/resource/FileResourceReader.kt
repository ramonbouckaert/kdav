package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.Member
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
    override suspend fun find(path: ResourcePath): Resource? =
        session.io { files.find(path)?.let { describer.describe(it) } }

    override suspend fun members(path: ResourcePath): List<Member> = session.io {
        val directory = files.existing(path)
        paths.require(directory, Privilege.ReadProperties)
        val inherited = locks.passedOnBy(directory)
        ordering.membersOf(directory).map { Member(it.name, describer.describeMember(it, inherited)) }
    }

    override suspend fun membersInParts(path: ResourcePath, use: suspend (parts: Flow<List<Member>>) -> Unit) {
        session.whileOpen(
            open = {
                val directory = files.existing(path)
                paths.require(directory, Privilege.ReadProperties)
                val inherited = locks.passedOnBy(directory)
                files.read(directory) to inherited // last, because nothing would close it if something failed after it
            },
            close = { (listing) -> listing.close() },
        ) { (listing, inherited) ->
            use(
                flow {
                    while (true) {
                        val part = session.io { nextMembers(listing, inherited) }
                        if (part.isEmpty()) break
                        emit(part)
                    }
                },
            )
        }
    }

    /** As many as can be found quickly, so that a slow disk does not hold up the first ones. Empty at the end. */
    private fun nextMembers(listing: OpenListing, inherited: List<Lock>): List<Member> {
        val end = System.nanoTime() + PART_TIME.inWholeNanoseconds
        val part = mutableListOf<Member>()
        do {
            val entry = files.nextMember(listing) ?: break
            part += Member(entry.name, describer.describeMember(entry, inherited))
        } while (part.size < PART_SIZE && System.nanoTime() < end)
        return part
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
