package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.PermissionStore
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.FilePermissions

internal class FilePermissionStore(
    private val session: Session,
    private val paths: AllowedPaths,
    private val permissions: FilePermissions,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
) : PermissionStore {
    override suspend fun updatePermissions(
        path: ResourcePath,
        lockTokens: Set<String>,
        update: (Resource) -> Map<Grantee, Set<Access>>,
    ): Unit = session.io {
        coordinator.change(path) { current ->
            paths.require(current, Privilege.WriteAcl)
            val updated = update(describer.describe(current))
            locks.requireToken(current, lockTokens)
            permissions.replace(current, updated)
        }
    }
}
