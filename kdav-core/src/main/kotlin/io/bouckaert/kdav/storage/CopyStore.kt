package io.bouckaert.kdav.storage

/**
 * Copies resources.
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface CopyStore {
    /**
     * Copies a resource and its properties. If there is already something of the same kind at [to], it is still
     * the same resource afterwards, with new content and properties. Anything else there is replaced. With
     * [recurse], the members of a collection are copied too, in the same way, except for any reported as failures.
     * If something at [to] could not be deleted, or the user may not use a path there, that is reported instead and
     * nothing is copied.
     */
    public suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult
}
