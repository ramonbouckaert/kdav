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
)
