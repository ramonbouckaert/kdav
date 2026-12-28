package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.FoundRedirect
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.RedirectStore
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.file.redirectOf
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.ResourceCreator
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import java.nio.file.FileSystemException

/** Keeps redirects as empty files that have the target recorded with them. */
internal class FileRedirectStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val creator: ResourceCreator,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
) : RedirectStore {
    override suspend fun findRedirect(path: ResourcePath): FoundRedirect? = session.io {
        try {
            val file = files.firstFile(path)
            val redirect = file?.let { redirectOf(it) { metadata.of(it) } }
            redirect?.let { FoundRedirect(files.pathOf(file), it) }
        } catch (_: FileSystemException) {
            null // whatever is wrong with the path, there is nothing there that the user can reach
        }
    }

    override suspend fun createRedirect(
        path: ResourcePath,
        redirect: Redirect,
        lockTokens: Set<String>,
        position: Position?,
    ): Unit = session.io {
        val target = files.newMember(path)
        paths.require(target, isDirectory = false, Privilege.Bind)
        coordinator.change(path.parent) { parent ->
            locks.requireToken(parent, lockTokens)
            creator.createFile(target, parent, position) { metadata.write(it, Schema.redirect, redirect) }
        }
    }

    override suspend fun updateRedirect(
        path: ResourcePath,
        lockTokens: Set<String>,
        update: (Resource) -> Redirect,
    ): Unit = session.io {
        coordinator.change(path) { current ->
            paths.require(current, Privilege.WriteProperties)
            val updated = update(describer.describe(current))
            locks.requireToken(current, lockTokens)
            metadata.write(current.path, Schema.redirect, updated)
        }
    }
}
