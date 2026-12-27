package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.storage.Resource

/** The value of the `DAV` header, which says what works where. */
internal object ComplianceClasses {
    /**
     * RFC 5842 section 8.1 and RFC 3744 section 7.2 want these from everything on the server. What is not a resource in
     * the store has no others.
     */
    const val EVERYWHERE = "bind, access-control"

    /**
     * That PATCH takes the format of SabreDAV. Clients ask the collection that they start with, so it has this too,
     * although PATCH works only on files.
     */
    private const val PARTIAL_UPDATE = "sabredav-partialupdate"

    /** RFC 4918 section 18, RFC 5689 section 3.1 and RFC 4437 section 16. */
    private const val IN_STORE = "1, 2, 3, extended-mkcol, $EVERYWHERE, redirectrefs, $PARTIAL_UPDATE"

    /** RFC 3648 section 10 allows this only for collections, and where there could be one. */
    private const val ORDERED_COLLECTIONS = "ordered-collections"

    /** For this [resource], or for a URL that has nothing if that is null. */
    fun of(resource: Resource?): String = listOfNotNull(
        IN_STORE,
        ORDERED_COLLECTIONS.takeIf { resource == null || resource.isCollection },
    ).joinToString()
}
