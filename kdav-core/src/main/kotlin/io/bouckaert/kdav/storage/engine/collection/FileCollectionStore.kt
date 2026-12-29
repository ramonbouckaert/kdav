package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.CollectionStore
import io.bouckaert.kdav.storage.Placement
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.operation.failureOf
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceCreator
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.record.RecordedOrder
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** Keeps collections as directories. */
internal class FileCollectionStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val creator: ResourceCreator,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
    private val ordering: MemberOrdering,
) : CollectionStore {
    override suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        orderingType: String?,
        position: Position?,
    ): Resource = session.io {
        if (path.isRoot) throw StoreException(Reason.AlreadyExists)
        val target = files.newMember(path)
        paths.require(target, isDirectory = true, Privilege.Bind)
        coordinator.change(path.parent) { parent ->
            locks.requireToken(parent, lockTokens)
            val isPlain = properties.isEmpty() && orderingType == null && position == null
            if (isPlain && !ordering.isOrdered(parent)) {
                files.requireFree(target)
                fileSystem.createDirectory(target)
            } else {
                creator.createDirectory(target, parent, position) {
                    metadata.writeProperties(it, properties)
                    if (orderingType != null) {
                        metadata.write(it, Schema.order, RecordedOrder(orderingType, emptyList()))
                    }
                }
            }
            describer.describe(files.existing(target))
        }
    }

    override suspend fun reorder(
        path: ResourcePath,
        placements: List<Placement>,
        lockTokens: Set<String>,
        orderingType: (Resource) -> String?,
    ): List<ResourceFailure> = session.io {
        coordinator.change(path) { current ->
            if (!current.isDirectory) throw StoreException(Reason.ParentNotFound)
            paths.require(current, Privilege.WriteProperties)
            val type = orderingType(describer.describe(current))
            locks.requireToken(current, lockTokens)
            reorder(current, path, type, placements)
        }
    }

    private fun reorder(
        directory: Entry,
        path: ResourcePath,
        type: String?,
        requested: List<Placement>,
    ): List<ResourceFailure> {
        val storedName = fileSystem.storedNames(directory)
        val placements = requested.map { Placement(storedName(it.name), it.position.with(storedName)) }
        val members = ordering.membersOf(directory).associateBy { it.name }
        val order = MemberOrder(members.keys)
        fun failure(name: String, cause: StoreException) =
            ResourceFailure(path / name, members[name]?.isDirectory == true, cause)

        val failures = placements.mapNotNull { (name, position) ->
            val reason = when {
                type == null -> Reason.NotOrdered
                name !in order || !order.place(name, position) -> Reason.PositionNotFound
                else -> null
            }
            reason?.let { failure(name, StoreException(it)) }
        }
        if (failures.isNotEmpty()) return failures.distinctBy { it.path }

        val isNewType = type != metadata.of(directory)[Schema.order]?.type
        val placed = if (isNewType) placements.mapTo(HashSet()) { it.name } else emptySet()
        val names = order.names.partition { it in placed }.let { (first, rest) -> first + rest }
        val cause = fileSystem.failureOf {
            val newOrder = type?.let { NewOrder(it, names, members.mapValues { (_, member) -> member.created }) }
            metadata.write(directory.path, Schema.order, newOrder?.toRecord())
        } ?: return emptyList()
        return if (isNewType) listOf(ResourceFailure(path, isCollection = true, cause))
        else placements.map { it.name }.distinct().map { failure(it, cause) }
    }
}
