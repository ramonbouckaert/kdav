package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.PropertyStore
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.file.newVersion
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.undoing
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import java.time.Instant
import javax.xml.namespace.QName
import org.w3c.dom.Element

internal class FilePropertyStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
    private val updates: FileUpdates,
) : PropertyStore {
    override suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String>,
        modified: Instant?,
        isExecutable: Boolean?,
        update: (Resource) -> Map<QName, Element>,
    ): Resource = session.io {
        coordinator.change(path) { current ->
            paths.require(current, Privilege.WriteProperties)
            val recorded = metadata.readAnyway(current.path)
            recorded.properties() // fails if they are damaged, rather than overwriting them
            val updated = update(describer.describe(current, recorded))
            locks.requireToken(current, lockTokens)
            // The content stays the same, and so does the entity tag if this is the time that the file has already.
            val time = modified?.takeIf { it != current.modified.toInstant() }
            try {
                if (time != null) {
                    metadata.write(current.path, Schema.version, newVersion())
                    updates.setModified(current.path, time)
                }
                isExecutable?.let { fileSystem.permissions.setExecutable(current, it) }
                metadata.writeProperties(current.path, updated)
            } catch (e: Exception) {
                if (time != null) {
                    e.undoing { metadata.restore(current.path, Schema.version, recorded) }
                    e.undoing { fileSystem.setModified(current.path, current.modified) }
                }
                if (isExecutable != null) e.undoing { fileSystem.permissions.restoreExecutable(current) }
                throw e
            }
            describer.describe(files.existing(current.path))
        }
    }
}
