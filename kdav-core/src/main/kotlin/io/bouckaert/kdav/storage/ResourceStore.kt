package io.bouckaert.kdav.storage

import io.bouckaert.kdav.UriReference
import io.bouckaert.kdav.User
import org.w3c.dom.Element
import java.io.InputStream
import java.nio.channels.WritableByteChannel
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.xml.namespace.QName

/**
 * Makes a resource a redirect reference (RFC 4437): requests for it are sent on to [target], which is a URI, or
 * relative to the URL of the resource itself.
 */
public data class Redirect(public val target: String, public val isPermanent: Boolean) {
    init {
        require(UriReference.parse(target) != null) { "Illegal URI" }
    }
}

/** The [redirect] that is at [path]. */
public class FoundRedirect(public val path: ResourcePath, public val redirect: Redirect)

/** A snapshot of a resource's state. */
public class Resource(
    public val isCollection: Boolean,
    public val created: Instant,
    public val modified: Instant,
    public val length: Long,
    /** A strong entity tag, including its quotes. Collections and redirects have none. */
    public val etag: String?,
    /** Null if no media type was recorded. */
    public val contentType: String?,
    /** Null unless this is a redirect reference, which has no content. */
    public val redirect: Redirect?,
    /** A URI for what decides the order of a collection's members, or null if they are in no particular order. */
    public val orderingType: String?,
    /** Every lock that covers this resource, wherever it was taken out. */
    public val locks: List<Lock>,
    /** Whether the user may change the [permissions], as the owner and root may. */
    public val canChangePermissions: Boolean,
    access: Lazy<Set<Access>>,
    permissions: Lazy<Permissions?>,
    properties: Lazy<Map<QName, Element>>,
    quota: Lazy<Quota?>,
    id: Lazy<UUID?>,
    sync: Lazy<Sync?>,
    canHaveVersions: Lazy<Boolean>,
    versions: Lazy<Versions?>,
    /** Whether this is a file that has other URLs too, which RFC 5842 calls bindings. */
    public val hasOtherBindings: Boolean = false,
    /** Whether anybody has permission to execute this file. Null unless this is a file with content. */
    public val isExecutable: Boolean? = null,
) {
    /** What the user may do. It is looked up when it is first read. */
    public val access: Set<Access> by access

    /** Looked up when they are first read, and null if the resource has gone by then. */
    public val permissions: Permissions? by permissions

    /** Properties set by clients. Each element is the whole property, and means the same outside its document. */
    public val properties: Map<QName, Element> by properties

    /** Known only for collections, and looked up when it is first read. */
    public val quota: Quota? by quota

    /**
     * Belongs to this resource for all time, whatever its URL. It is looked up when it is first read, and null if
     * the resource has gone by then.
     */
    public val id: UUID? by id

    /** Looked up when it is first read, and null unless this is a collection whose changes can be found out. */
    public val sync: Sync? by sync

    /**
     * Whether files here can be put under version control: this one, or the ones in this collection. It is looked up
     * when it is first read.
     */
    public val canHaveVersions: Boolean by canHaveVersions

    /** Looked up when they are first read, and null unless this is a file that is under version control. */
    public val versions: Versions? by versions
}

/** The versions of a file (RFC 3253). */
public class Versions(
    /** From old to new. There is at least one. */
    public val all: List<Version>,
    /** The one that the file was when it was last checked in. */
    public val current: Version,
    /** Whether the file still has the same content and properties as the [current] version. */
    public val isCheckedIn: Boolean,
)

/** A state that a file has had, which never changes. */
public class Version(
    /** Identifies this version for all time. It can be a segment of a path. */
    public val id: String,
    /** Tells people which of the file's versions this is. */
    public val name: String,
    /** The file as it was. The user may at most read it. */
    public val resource: Resource,
    /** The [id] of the version that was changed to make this one, or null if this is the first. */
    public val predecessor: String?,
    /** The [id]s of the versions that have this one as their [predecessor]. */
    public val successors: List<String>,
    /** Whether the file was this version until it was changed, and has not been checked in since. */
    public val isCheckedOut: Boolean,
)

/** Every sync token starts with this, which tells them from lock tokens. */
public const val SYNC_TOKEN_PREFIX: String = "tag:bouckaert.io,2026:kdav-sync/"

/** The state of everything in a collection (RFC 6578). */
public interface Sync {
    /** Stands for the present state. It is a URI, looked up each time, and one state can have several. */
    public val token: String

    /** Whether the collection still has the state that [token] stands for. */
    public fun isCurrent(token: String): Boolean
}

/** What a client has to do to know the state of a collection that [token] stands for. */
public class SyncResult(
    public val changes: List<Change>,
    public val token: String,
    /** False if there is more, which can be asked for with the [token]. */
    public val isComplete: Boolean,
)

/** What happened to a member of a collection, or to something further down. */
public class Change(public val path: ResourcePath, public val isCollection: Boolean, public val kind: Kind) {
    public enum class Kind {
        /** It is new, or has changed. */
        Changed,

        /** There is nothing there any more. If it was a collection, that goes for everything in it too. */
        Removed,

        /** It is a collection, and new or no longer readable, but what happens in it is not reported. */
        NotCovered,
    }
}

/** Storage in bytes, shared by everything under the same limit. */
public class Quota(public val available: Long, public val used: Long)

public class Member(public val name: String, public val resource: Resource)

/** The content of a non-collection, consistent with [resource]. The caller closes [stream]. */
public class Content(public val resource: Resource, public val stream: InputStream)

public class PutResult(public val created: Boolean, public val resource: Resource)

/** A resource that stopped part of an operation. */
public class ResourceFailure(
    public val path: ResourcePath,
    public val isCollection: Boolean,
    public val cause: StoreException,
)

/** The result of a copy or move. */
public class TransferResult(
    /** False if something was replaced. */
    public val created: Boolean,
    public val failures: List<ResourceFailure>,
    /** What is now at the destination, or null if the copy or move did not happen. */
    public val resource: Resource? = null,
)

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

/**
 * The resource at [path] is locked. Without [isConflict], the request needed a token for [lock] or for another lock
 * on the same resource. With it, [lock] rules out another one that would have covered the resource too.
 */
public class LockedException(
    public val lock: Lock,
    public val path: ResourcePath,
    public val isConflict: Boolean,
) : StoreException(Reason.Locked)

/** A [member] of a collection stopped something that had to be done to all of it or not at all. */
public class MemberException(public val member: ResourceFailure) : StoreException(member.cause.reason, member.cause)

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
public interface ResourceStore {
    /**
     * This store as [user] sees it: with their file permissions, and able to use only their own locks.
     * Fails if this process may not act as their Linux user.
     */
    public fun actingAs(user: User): ResourceStore

    public suspend fun find(path: ResourcePath): Resource?

    /** The first redirect on the way to [path], which can be at [path] itself. Null if there is none. */
    public suspend fun findRedirect(path: ResourcePath): FoundRedirect?

    /** The members of a collection, in order if it is ordered. */
    public suspend fun members(path: ResourcePath): List<Member>

    /** Opens the file at [path], or the [version] of it that has this ID. */
    public suspend fun open(path: ResourcePath, version: String? = null): Content

    /**
     * Creates or replaces a non-collection. Nothing changes if [write] fails. A null [contentType]
     * leaves the recorded value alone. [properties] are added to those already set. The modification time becomes
     * [modified], to the second, unless the user may not set it.
     */
    public suspend fun put(
        path: ResourcePath,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        modified: Instant? = null,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult

    /**
     * Creates a non-collection in [collection], with the first of [names] that is free. Nothing changes if
     * [write] fails. [check] is given the collection. The modification time becomes [modified], to the second.
     */
    public suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        modified: Instant? = null,
        check: (Resource) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): Member

    /**
     * Replaces a resource's properties with the result of [update], and its modification time with [modified], to the
     * second. With [isExecutable], whoever can read the file gets permission to execute it, or everybody loses that.
     * This happens all at once or not at all. [update] is called with other changes through this store to that
     * resource held off. Throwing cancels the change.
     */
    public suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        modified: Instant? = null,
        isExecutable: Boolean? = null,
        update: (Resource) -> Map<QName, Element>,
    )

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

    /** Creates a collection with all of its [properties], or not at all. With an [orderingType] it is ordered. */
    public suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element> = emptyMap(),
        lockTokens: Set<String> = emptySet(),
        orderingType: String? = null,
        position: Position? = null,
    )

    /**
     * Changes the order of a collection's members. [orderingType] is called with other changes through this store to
     * the collection held off, and returns the type that it is to have. Throwing cancels the change. The [placements]
     * are made one after the other. If the type changes, members without one come after those that have one.
     * If anything fails, that is returned and nothing has changed.
     */
    public suspend fun reorder(
        path: ResourcePath,
        placements: List<Placement>,
        lockTokens: Set<String> = emptySet(),
        orderingType: (Resource) -> String?,
    ): List<ResourceFailure>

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

    /** Deletes a resource and everything in it, returning what could not be deleted. */
    public suspend fun delete(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        check: (Resource?) -> Unit,
    ): List<ResourceFailure>

    /** Like [delete], except that if anything cannot be deleted, nothing is. */
    public suspend fun unbind(path: ResourcePath, lockTokens: Set<String> = emptySet())

    /**
     * Gives the non-collection at [from] another path, [to], replacing anything already there. After that neither
     * is more real than the other: the resource exists until its last path is deleted. If this fails, nothing has
     * changed. Returns false if something was replaced.
     */
    public suspend fun bind(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): Boolean

    /**
     * Copies a resource and its properties. If there is already something of the same kind at [to], it is still
     * the same resource afterwards, with new content and properties. Anything else there is replaced. With
     * [recurse], the members of a collection are copied too, in the same way, except for any reported as failures.
     * If something at [to] could not be deleted, that is reported instead and nothing is copied. With the ID of a
     * [version], that version of the file at [from] is copied.
     */
    public suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        version: String? = null,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult

    /**
     * Moves a resource and everything in it, replacing anything already at [to]. If something there
     * could not be deleted, or something in the source is locked, that is reported and nothing has changed.
     * Locks are left behind, but any on [to] itself remain.
     */
    public suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult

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

    /**
     * All versions of the file that had the [version] with this ID when it was at [path], from old to new. It can have
     * been deleted since. Empty if there is no such version.
     */
    public suspend fun versions(path: ResourcePath, version: String): List<Version>

    /**
     * Keeps the present state of a file as a new version, which puts the file under version control if it was not.
     * [isWanted] is called like a `check`, and if it returns false this does nothing and returns null.
     */
    public suspend fun addVersion(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        isWanted: (Resource) -> Boolean,
    ): Version?

    /**
     * Gives a file the content and properties of the [version] with this ID, which is its current one from then on.
     * Fails unless the file is checked in and has that version. If this fails, nothing has changed.
     */
    public suspend fun restoreVersion(
        path: ResourcePath,
        version: String,
        lockTokens: Set<String> = emptySet(),
        check: (Resource) -> Unit,
    ): Resource

    /** Deletes what was kept for sync tokens that are now too old. This has to be called from time to time. */
    public suspend fun removeExpired()
}
