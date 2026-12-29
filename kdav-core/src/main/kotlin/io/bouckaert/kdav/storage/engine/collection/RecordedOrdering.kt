package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.filesystem.undoing
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.MetadataStore
import io.bouckaert.kdav.storage.metadata.Schema
import io.bouckaert.kdav.storage.metadata.record.RecordedOrder
import java.nio.file.Path

/** Records the order of members with the collection that they are in. */
internal class RecordedOrdering(
    private val files: ResourceFiles,
    private val tree: FileTree,
    private val metadata: MetadataStore,
    private val locks: ResourceLocks,
) : MemberOrdering {
    override fun membersOf(collection: Entry): List<Entry> {
        val members = files.membersOf(collection)
        val order = metadata.of(collection)[Schema.order]
        return if (order == null) members else members.sortedBy(order)
    }

    override fun isOrdered(collection: Entry): Boolean = metadata.of(collection)[Schema.order] != null

    /** Anything that is not in the [order], such as what another program has added, comes last, oldest first. */
    private fun List<Entry>.sortedBy(order: RecordedOrder): List<Entry> {
        val rest = associateByTo(HashMap()) { it.name }
        return order.names.mapNotNull { rest.remove(it) } +
            rest.values.sortedWith(compareBy({ it.created }, { it.name }))
    }

    override fun requirePlace(target: Path, position: Position?, lockTokens: Set<String>) {
        if (position == null) return
        val parent = files.existing(target.parent)
        newOrder(parent, metadata.of(parent), target, null, position)
        locks.requireToken(parent, lockTokens) // the order belongs to the collection
    }

    /**
     * The order after [member] has become the one at [target], in [parent], which has this [recorded] now. If it was
     * there before under another name, that is [renamed]. Null if the members are in no particular order.
     */
    private fun newOrder(
        parent: Entry,
        recorded: Metadata,
        target: Path,
        member: Entry?,
        position: Position?,
        renamed: String? = null,
    ): NewOrder? {
        val order = recorded[Schema.order]
            ?: if (position == null) return null else throw StoreException(Reason.NotOrdered)
        val members = files.membersOf(parent).sortedBy(order)
        val names = MemberOrder(members.map { it.name })
        val name = target.fileName.toString()
        if (renamed != null) names.rename(renamed, name)
        val place = position?.with(tree.storedNames(parent)) ?: Position.Last.takeIf { name !in names }
        if (place != null && !names.place(name, place)) throw StoreException(Reason.PositionNotFound)
        val created = members.associateTo(HashMap()) { it.name to it.created }
        if (member != null) created[name] = member.created
        return NewOrder(order.type, names.names, created)
    }

    override fun <T> placing(
        parent: Entry,
        target: Path,
        member: Entry,
        position: Position?,
        renamed: String?,
        isDone: (T) -> Boolean,
        add: () -> T,
    ): T {
        val previous = metadata.of(parent)
        val order = newOrder(parent, previous, target, member, position, renamed) ?: return add()
        metadata.write(parent.path, Schema.order, order.toRecord())
        val result = try {
            add()
        } catch (e: Exception) {
            e.undoing { metadata.restore(parent.path, Schema.order, previous) }
            throw e
        }
        if (!isDone(result)) metadata.restore(parent.path, Schema.order, previous)
        return result
    }

    override fun <T> updating(existing: Entry, position: Position?, isDone: (T) -> Boolean, update: () -> T): T {
        if (position == null) return update()
        val parent = files.existing(existing.path.parent)
        return placing(parent, existing.path, existing, position, null, isDone, update)
    }
}
