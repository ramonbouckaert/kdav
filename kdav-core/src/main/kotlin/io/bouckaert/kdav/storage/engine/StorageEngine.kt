package io.bouckaert.kdav.storage.engine

import io.bouckaert.kdav.AccessRule
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.BindingStore
import io.bouckaert.kdav.storage.CollectionStore
import io.bouckaert.kdav.storage.ContentStore
import io.bouckaert.kdav.storage.CopyStore
import io.bouckaert.kdav.storage.Housekeeping
import io.bouckaert.kdav.storage.LockStore
import io.bouckaert.kdav.storage.MoveStore
import io.bouckaert.kdav.storage.PermissionStore
import io.bouckaert.kdav.storage.PropertyStore
import io.bouckaert.kdav.storage.RedirectStore
import io.bouckaert.kdav.storage.ResourceReader
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.SyncStore
import io.bouckaert.kdav.storage.WatchStore
import io.bouckaert.kdav.storage.filesystem.FileSystem

/**
 * A store that keeps resources in files and directories. It has a part for each of a store's roles, and needs nothing
 * from the file system but what [FileSystem] has.
 */
internal class StorageEngine private constructor(
    private val shared: SharedParts,
    private val fileSystem: FileSystem,
    parts: UserParts,
) : ResourceStore,
    ResourceReader by parts.reader,
    ContentStore by parts.content,
    PropertyStore by parts.properties,
    PermissionStore by parts.permissions,
    CollectionStore by parts.collections,
    RedirectStore by parts.redirects,
    BindingStore by parts.bindings,
    CopyStore by parts.copies,
    MoveStore by parts.moves,
    LockStore by parts.lockStore,
    SyncStore by parts.sync,
    WatchStore by parts.watches,
    Housekeeping by parts.housekeeping {
    /**
     * Acts for the user with this name, or if that is null, for nobody in particular. They may do only what the [rules]
     * allow, or if that is null, everything.
     */
    constructor(shared: SharedParts, fileSystem: FileSystem, user: String? = null, rules: List<AccessRule>? = null) :
        this(shared, fileSystem, UserParts(shared, fileSystem, user, rules))

    override fun actingAs(user: User): StorageEngine =
        StorageEngine(shared, fileSystem.actingAs(user.systemUser), user.name, user.allowed)
}
