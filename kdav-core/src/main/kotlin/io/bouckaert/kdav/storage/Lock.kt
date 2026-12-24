package io.bouckaert.kdav.storage

import io.bouckaert.kdav.User
import org.w3c.dom.Element
import java.time.Duration
import java.time.Instant

/** A write lock (RFC 4918 section 7), as it was when it was read. */
public class Lock(
    /** A URI, unique for all time. */
    public val token: String,
    /** Where the lock was taken out. */
    public val root: ResourcePath,
    public val isRootCollection: Boolean,
    /** Shared if false. */
    public val isExclusive: Boolean,
    /** Whether the lock covers everything beneath [root]. */
    public val isInfinite: Boolean,
    /** What the client said about who owns the lock: a whole `DAV:owner` element, meaningful outside its document. */
    public val owner: Element?,
    /** The name of the [User] who took out the lock. Nobody else can use it (RFC 4918 section 6.4). */
    public val creator: String?,
    public val expires: Instant,
    /** How long the lock had left. */
    public val remaining: Duration,
) {
    internal fun until(expires: Instant, remaining: Duration): Lock =
        Lock(token, root, isRootCollection, isExclusive, isInfinite, owner, creator, expires, remaining)
}

/** What a client asks for in a new lock. The properties are those of [Lock]. */
public class LockRequest(
    public val isExclusive: Boolean,
    public val isInfinite: Boolean,
    public val owner: Element?,
    public val timeout: Duration,
)

/** A new lock. [created] is true if there was nothing at the URL, so an empty file was created there. */
public class LockResult(public val created: Boolean, public val lock: Lock, public val resource: Resource)
