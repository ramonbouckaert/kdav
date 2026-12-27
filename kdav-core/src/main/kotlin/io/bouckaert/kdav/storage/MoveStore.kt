package io.bouckaert.kdav.storage

/**
 * Moves resources.
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface MoveStore {
    /**
     * Moves a resource and everything in it, replacing anything already at [to]. If something there
     * could not be deleted, or something in the source is locked or may not be moved by the user, that is reported and
     * nothing has changed.
     * Locks are left behind, but any on [to] itself remain.
     */
    public suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult
}
