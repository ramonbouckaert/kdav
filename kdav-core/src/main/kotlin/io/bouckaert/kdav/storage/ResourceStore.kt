package io.bouckaert.kdav.storage

import io.bouckaert.kdav.User
import org.w3c.dom.Element
import java.io.InputStream
import java.nio.channels.WritableByteChannel
import java.time.Duration
import java.time.Instant
import javax.xml.namespace.QName

/** A snapshot of a resource's state. */
public class Resource(
    public val isCollection: Boolean,
    public val created: Instant,
    public val modified: Instant,
    public val length: Long,
    /** A strong entity tag, including its quotes. Collections have none. */
    public val etag: String?,
    /** Null if no media type was recorded. */
    public val contentType: String?,
    /** Every lock that covers this resource, wherever it was taken out. */
    public val locks: List<Lock>,
    properties: Lazy<Map<QName, Element>>,
    quota: Lazy<Quota?>,
) {
    /** Properties set by clients. Each element is the whole property, and means the same outside its document. */
    public val properties: Map<QName, Element> by properties

    /** Known only for collections, and looked up when it is first read. */
    public val quota: Quota? by quota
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
    }
}

/**
 * Something is locked. Without [isConflict], the request needed a token for [lock] or for another lock
 * on the same resource. With it, [lock] rules out the new lock that was asked for.
 */
public class LockedException(public val lock: Lock, public val isConflict: Boolean) : StoreException(Reason.Locked)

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
 */
public interface ResourceStore {
    /**
     * This store as [user] sees it: with their file permissions, and able to use only their own locks.
     * Fails if this process may not act as their Linux user.
     */
    public fun actingAs(user: User): ResourceStore

    public suspend fun find(path: ResourcePath): Resource?

    public suspend fun members(path: ResourcePath): List<Member>

    public suspend fun open(path: ResourcePath): Content

    /**
     * Creates or replaces a non-collection. Nothing changes if [write] fails. A null [contentType]
     * leaves the recorded value alone. [properties] are added to those already set.
     */
    public suspend fun put(
        path: ResourcePath,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String> = emptySet(),
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult

    /**
     * Creates a non-collection in [collection], with the first of [names] that is free. Nothing changes if
     * [write] fails. [check] is given the collection.
     */
    public suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String> = emptySet(),
        check: (Resource) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): Member

    /**
     * Replaces a resource's properties with the result of [update], all at once or not at all. [update]
     * is called with other changes through this store to that resource held off. Throwing cancels the change.
     */
    public suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        update: (Resource) -> Map<QName, Element>,
    )

    /** Creates a collection with all of its [properties], or not at all. */
    public suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element> = emptyMap(),
        lockTokens: Set<String> = emptySet(),
    )

    /** Deletes a resource and everything in it, returning what could not be deleted. */
    public suspend fun delete(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        check: (Resource?) -> Unit,
    ): List<ResourceFailure>

    /**
     * Copies a resource and its properties, replacing anything already at [to]. With [recurse], the
     * members of a collection are copied too, except for any reported as failures. If something at
     * [to] could not be deleted, that is reported instead and nothing is copied.
     */
    public suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String> = emptySet(),
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult

    /**
     * Moves a resource and everything in it, replacing anything already at [to]. If something there
     * could not be deleted, or something in the source is locked, that is reported and nothing is moved.
     * Locks are left behind, but any on [to] itself remain.
     */
    public suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult

    /** Locks a resource, first creating an empty file if there is nothing at [path]. */
    public suspend fun lock(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String> = emptySet(),
        check: (Resource?) -> Unit,
    ): LockResult

    /** Restarts a lock's timeout. Returns false if [token] is not for a lock that covers [path]. */
    public suspend fun refreshLock(path: ResourcePath, token: String, timeout: Duration): Boolean

    /** Removes a lock. Returns false if [token] is not for a lock that covers [path]. */
    public suspend fun unlock(path: ResourcePath, token: String): Boolean
}
