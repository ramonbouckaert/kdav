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
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.FileVersions
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileContents
import java.nio.channels.Channels

internal class FileResourceReader(
    private val session: Session,
    private val files: ResourceFiles,
    private val contents: FileContents,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val ordering: MemberOrdering,
    private val versions: FileVersions,
) : ResourceReader {
    override suspend fun find(path: ResourcePath): Resource? =
        session.io { files.find(path)?.let { describer.describe(it) } }

    override suspend fun members(path: ResourcePath): List<Member> = session.io {
        val directory = files.existing(path)
        val inherited = locks.passedOnBy(directory)
        ordering.membersOf(directory).map { Member(it.name, describer.describeMember(it, inherited)) }
    }

    override suspend fun open(path: ResourcePath, version: String?): Content = session.io {
        if (version != null) {
            val saved = versions.readable(path, version)
            return@io open(saved.entry, saved.resource)
        }
        val entry = files.existing(path)
        if (entry.isDirectory) throw StoreException(Reason.IsCollection)
        // Held so that an overwrite cannot fall between reading the metadata and opening the file.
        coordinator.hold(entry) {
            val current = files.existing(entry.path)
            open(current, describer.describe(current))
        }
    }

    private fun open(file: Entry, resource: Resource) =
        Content(resource, Channels.newInputStream(contents.openToRead(file.path)))
}
