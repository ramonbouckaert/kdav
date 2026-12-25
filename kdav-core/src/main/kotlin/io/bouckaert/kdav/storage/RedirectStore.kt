package io.bouckaert.kdav.storage

/**
 * Stores redirect references (RFC 4437).
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface RedirectStore {
    /** The first redirect on the way to [path], which can be at [path] itself. Null if there is none. */
    public suspend fun findRedirect(path: ResourcePath): FoundRedirect?

    /** Creates a redirect reference. */
    public suspend fun createRedirect(
        path: ResourcePath,
        redirect: Redirect,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
    )

    /**
     * Changes a redirect reference to the result of [update], which is called with other changes through this
     * store to that resource held off. Throwing cancels the change.
     */
    public suspend fun updateRedirect(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        update: (Resource) -> Redirect,
    )
}
