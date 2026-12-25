package io.bouckaert.kdav.storage

/** Finds out what has changed in collections (RFC 6578). */
public interface SyncStore {
    /**
     * What has changed in the collection at [path] since it had the state that [token] stands for, or without one,
     * everything in it. This covers its members, and with [recurse] also what is in those. It is at most the first
     * [limit] changes. Null if the token is not for this collection, or too old.
     */
    public suspend fun changes(
        path: ResourcePath,
        token: String?,
        recurse: Boolean,
        limit: Int = Int.MAX_VALUE,
    ): SyncResult?

    /** Deletes what was kept for sync tokens that are now too old. This has to be called from time to time. */
    public suspend fun removeExpired()
}
