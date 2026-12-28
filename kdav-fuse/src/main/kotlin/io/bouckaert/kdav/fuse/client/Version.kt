package io.bouckaert.kdav.fuse.client

/** What the server says about a file that we have just changed. Older servers do not say when it was [modified]. */
internal class Version(
    val etag: String?,
    /** Seconds since the start of 1970, or null if the server does not say. */
    val modified: Long?,
)
