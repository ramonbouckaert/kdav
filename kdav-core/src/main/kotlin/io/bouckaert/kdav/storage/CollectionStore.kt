package io.bouckaert.kdav.storage

import org.w3c.dom.Element
import javax.xml.namespace.QName

/**
 * Creates collections, and changes the order of their members (RFC 3648).
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface CollectionStore {
    /**
     * Creates a collection with all of its [properties], or not at all, and returns it. With an [orderingType] it is
     * ordered.
     */
    public suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element> = emptyMap(),
        lockTokens: Set<String> = emptySet(),
        orderingType: String? = null,
        position: Position? = null,
    ): Resource

    /**
     * Changes the order of a collection's members. [orderingType] is called with other changes through this store to
     * the collection held off, and returns the type that it is to have. Throwing cancels the change. The [placements]
     * are made one after the other. If the type changes, members without one come after those that have one.
     * If anything fails, that is returned and nothing has changed.
     */
    public suspend fun reorder(
        path: ResourcePath,
        placements: List<Placement>,
        lockTokens: Set<String> = emptySet(),
        orderingType: (Resource) -> String?,
    ): List<ResourceFailure>
}
