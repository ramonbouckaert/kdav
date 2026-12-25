package io.bouckaert.kdav.storage

/**
 * Changes who may do what with resources (RFC 3744).
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface PermissionStore {
    /**
     * Replaces the permissions on a resource with the result of [update], which is called with other changes through
     * this store to that resource held off. Throwing cancels the change. Whatever is later added to a collection
     * gets the same permissions, but what is already there keeps its own.
     */
    public suspend fun updatePermissions(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        update: (Resource) -> Map<Grantee, Set<Access>>,
    )
}
