package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceReader
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.OpenFiles
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.FileContents
import java.nio.channels.Channels

internal class FileResourceReader(
    private val session: Session,
    private val files: ResourceFiles,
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
        val inherited = locks.passedOnBy(directory)
        ordering.membersOf(directory).map { Member(it.name, describer.describeMember(it, inherited)) }
    }

    override suspend fun open(path: ResourcePath): Content = session.io {
        // Held so that an overwrite cannot fall between reading the metadata and opening the file.
        coordinator.hold(path) { current ->
            if (current.isDirectory) throw StoreException(Reason.IsCollection)
            val resource = describer.describe(current)
            val stream = Channels.newInputStream(contents.openToRead(current.path))
            Content(resource, openFiles.reading(current, stream))
        }
    }
}
