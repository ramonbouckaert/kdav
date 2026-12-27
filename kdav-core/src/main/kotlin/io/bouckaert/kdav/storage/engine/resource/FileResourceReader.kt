package io.bouckaert.kdav.storage.engine.resource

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
import io.bouckaert.kdav.storage.filesystem.FileContents
import io.bouckaert.kdav.storage.filesystem.OpenListing
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.nio.channels.Channels
import kotlin.time.Duration.Companion.milliseconds

internal class FileResourceReader(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val contents: FileContents,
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
        paths.require(directory)
        val inherited = locks.passedOnBy(directory)
        ordering.membersOf(directory).map { Member(it.name, describer.describeMember(it, inherited)) }
    }

    override suspend fun membersInParts(path: ResourcePath, use: suspend (parts: Flow<List<Member>>) -> Unit) {
        var listing: OpenListing? = null // set in there, because a result is lost if this is cancelled at that moment
        try {
            val inherited = session.io {
                val directory = files.existing(path)
                paths.require(directory)
                listing = files.read(directory)
                locks.passedOnBy(directory)
            }
            use(
                flow {
                    while (true) {
                        val part = session.io { nextMembers(listing!!, inherited) }
                        if (part.isEmpty()) break
                        emit(part)
                    }
                },
            )
        } finally {
            withContext(NonCancellable) { session.io { listing?.close() } }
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

    override suspend fun open(path: ResourcePath): Content = session.io {
        // Held so that an overwrite cannot fall between reading the metadata and opening the file.
        coordinator.hold(path) { current ->
            if (current.isDirectory) throw StoreException(Reason.IsCollection)
            paths.require(current)
            val resource = describer.describe(current)
            val stream = Channels.newInputStream(contents.openToRead(current.path))
            Content(resource, openFiles.reading(current, stream))
        }
    }

    private companion object {
        const val PART_SIZE = 500
        val PART_TIME = 100.milliseconds
    }
}
