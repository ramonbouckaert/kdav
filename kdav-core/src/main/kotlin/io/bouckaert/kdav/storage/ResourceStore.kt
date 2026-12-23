package io.bouckaert.kdav.storage

import java.io.InputStream
import java.nio.channels.WritableByteChannel
import java.time.Instant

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
    public val contentLanguage: String?,
)

public class Member(public val name: String, public val resource: Resource)

/** The content of a non-collection, consistent with [resource]. The caller closes [stream]. */
public class Content(public val resource: Resource, public val stream: InputStream)

public class PutResult(public val created: Boolean, public val resource: Resource)

/** A resource that could not be deleted. */
public class DeleteFailure(public val path: ResourcePath, public val reason: StoreException.Reason)

public class StoreException(public val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    public enum class Reason {
        NotFound,
        ParentNotFound,
        AlreadyExists,
        IsCollection,
        Forbidden,
        NameTooLong,
        InsufficientStorage,
    }
}

/**
 * Where resources live. Failures are reported as [StoreException].
 *
 * `check` parameters are called with the current resource (null if unmapped) immediately before the
 * change, with other changes through this store to that resource held off. Throwing cancels the change.
 */
public interface ResourceStore {
    public suspend fun find(path: ResourcePath): Resource?

    public suspend fun members(path: ResourcePath): List<Member>

    public suspend fun open(path: ResourcePath): Content

    /**
     * Creates or replaces a non-collection. Nothing changes if [write] fails. A null [contentType] or
     * [contentLanguage] leaves the recorded value alone.
     */
    public suspend fun put(
        path: ResourcePath,
        contentType: String?,
        contentLanguage: String?,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult

    public suspend fun createCollection(path: ResourcePath)

    /** Deletes a resource and everything in it, returning what could not be deleted. */
    public suspend fun delete(path: ResourcePath, check: (Resource?) -> Unit): List<DeleteFailure>
}
