package io.bouckaert.kdav.protocol.property

/**
 * The lists of more collections, which a client wants with that of the one that it asks for. It gets as many as fit,
 * in this order.
 */
internal class ListsRequest(
    /** How many resources there can be in all of these lists together. */
    val maxFiles: Int,
    /** Whether this is also about all collections beneath each of them, and beneath the first one. */
    val isDeep: Boolean,
    val hrefs: List<String>,
)
