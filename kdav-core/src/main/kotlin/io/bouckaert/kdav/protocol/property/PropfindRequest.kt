package io.bouckaert.kdav.protocol.property

/** What a client asks for with PROPFIND. */
internal class PropfindRequest(
    val properties: PropertyRequest,
    /** Which properties of the collections above the resource it wants too. Null if it does not want these. */
    val ofAncestors: PropertyRequest? = null,
    /** What else the client wants listed. */
    val lists: ListsRequest? = null,
)
