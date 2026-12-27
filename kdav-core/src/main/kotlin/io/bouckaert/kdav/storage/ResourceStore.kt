package io.bouckaert.kdav.storage

import io.bouckaert.kdav.User

/** Names that start with this are for kdav's own use. A store must hide them, and refuse to create them. */
public const val RESERVED_PREFIX: String = ".kdav-"

/**
 * Where resources live. Failures are reported as [StoreException].
 *
 * `check` parameters are called with the current resource (null if unmapped) immediately before the
 * change, with other changes through this store to that resource held off. Throwing cancels the change.
 *
 * `lockTokens` are the lock tokens submitted with a request. A change to anything locked fails with
 * [LockedException] unless they include a token for it.
 *
 * `position` is where a member goes in a collection that is ordered. Without it, a new member goes last, and one that
 * replaces another or is renamed keeps the place.
 */
public interface ResourceStore :
    ResourceReader,
    ContentStore,
    PropertyStore,
    PermissionStore,
    CollectionStore,
    RedirectStore,
    BindingStore,
    CopyStore,
    MoveStore,
    LockStore,
    SyncStore,
    WatchStore,
    Housekeeping {
    /**
     * This store as [user] sees it: with their file permissions, only for the paths that they may use, and able to use
     * only their own locks. Something that is at another path can be found, but nothing else can be done with it.
     * Fails if this process may not act as their Linux user.
     */
    public fun actingAs(user: User): ResourceStore
}
