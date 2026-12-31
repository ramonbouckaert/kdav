package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.protocol.property.MODIFIED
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

    /**
     * That there is kdav's own property [MODIFIED], and the same in a header. RFC 4918 section 10.1 wants a URL for
     * what is not in an RFC. The namespace of the property has a comma, at which many clients would split it.
     */
    private const val EXACT_TIMES = "<https://bouckaert.io/kdav/modified>"

    /** That a PROPFIND can ask for ancestors, and for the lists of several collections. */
    private const val MORE_LISTS = "<https://bouckaert.io/kdav/lists>"

    /** RFC 4918 section 18, RFC 5689 section 3.1 and RFC 4437 section 16. */
    private const val IN_STORE =
        "1, 2, 3, extended-mkcol, $EVERYWHERE, redirectrefs, $PARTIAL_UPDATE, $EXACT_TIMES, $MORE_LISTS"

    /** RFC 3648 section 10 allows this only for collections, and where there could be one. */
    private const val ORDERED_COLLECTIONS = "ordered-collections"

    /** For this [resource], or for a URL that has nothing if that is null. */
    fun of(resource: Resource?): String = listOfNotNull(
        IN_STORE,
        ORDERED_COLLECTIONS.takeIf { resource == null || resource.isCollection },
    ).joinToString()
}
