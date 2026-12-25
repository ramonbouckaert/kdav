package io.bouckaert.kdav.storage

/**
 * Gives resources paths, and takes them away (RFC 5842).
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface BindingStore {
    /**
     * Gives the non-collection at [from] another path, [to], replacing anything already there. After that neither
     * is more real than the other: the resource exists until its last path is deleted. If this fails, nothing has
     * changed. Returns false if something was replaced.
     */
    public suspend fun bind(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): Boolean

    /** Like [delete], except that if anything cannot be deleted, nothing is. */
    public suspend fun unbind(path: ResourcePath, lockTokens: Set<String> = emptySet())

    /** Deletes a resource and everything in it, returning what could not be deleted. */
    public suspend fun delete(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        check: (Resource?) -> Unit,
    ): List<ResourceFailure>
}
