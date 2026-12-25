package io.bouckaert.kdav.storage

/** Keeps a store from filling up with what nobody needs any more. */
public interface Housekeeping {
    /**
     * Deletes what was kept for sync tokens that are now too old, and what is left of changes that were interrupted.
     * This has to be called from time to time. It can take a while.
     */
    public suspend fun removeExpired()
}
