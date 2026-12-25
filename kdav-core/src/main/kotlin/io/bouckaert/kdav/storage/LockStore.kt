package io.bouckaert.kdav.storage

import java.time.Duration

/**
 * Locks resources (RFC 4918 section 6).
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface LockStore {
    /** Locks a resource, first creating an empty file if there is nothing at [path]. */
    public suspend fun lock(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (Resource?) -> Unit,
    ): LockResult

    /** Restarts a lock's timeout. Returns false if [token] is not for a lock that covers [path]. */
    public suspend fun refreshLock(path: ResourcePath, token: String, timeout: Duration): Boolean

    /** Removes a lock. Returns false if [token] is not for a lock that covers [path]. */
    public suspend fun unlock(path: ResourcePath, token: String): Boolean
}
