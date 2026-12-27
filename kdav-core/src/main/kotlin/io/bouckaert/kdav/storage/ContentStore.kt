package io.bouckaert.kdav.storage

/**
 * Stores content that clients send.
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface ContentStore {
    /**
     * Creates a non-collection with what is in the [upload], or replaces the content of one. An upload with an
     * [offset][Upload.offset] replaces only a part. It can create something too, but only if nothing comes before it.
     */
    public suspend fun put(
        path: ResourcePath,
        upload: Upload,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (Resource?) -> Unit,
    ): PutResult

    /**
     * Creates a non-collection in [collection] with what is in the [upload], and the first of [names] that is free.
     * [check] is given the collection.
     */
    public suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        upload: Upload,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (Resource) -> Unit,
    ): Member
}
