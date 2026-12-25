package io.bouckaert.kdav.storage

public open class StoreException(public val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    public enum class Reason {
        NotFound,
        ParentNotFound,
        AlreadyExists,
        IsCollection,
        Forbidden,

        /** The user does not have the permission that this needs. */
        NotPermitted,

        /** Only the owner, the owning group and everyone else can have permissions here. */
        NamedPermissionsNotSupported,

        /** Something has this name that is not a resource, or the name is reserved. */
        NameNotAllowed,
        NameTooLong,

        /** The storage has a limit, and it has been reached. */
        QuotaExceeded,

        /** The storage itself is full. */
        DiskFull,

        /** There is space, but this is more than can be recorded about one resource. */
        InsufficientStorage,
        Locked,

        /** The resource cannot be moved, because the destination is on another dataset. */
        DifferentDataset,

        /** A position was given for a member of a collection that is not ordered. */
        NotOrdered,

        /** A position was given that is relative to something that is not another member of the collection. */
        PositionNotFound,

        /** Something stopped the storage from keeping a version. */
        VersionNotKept,
    }
}
