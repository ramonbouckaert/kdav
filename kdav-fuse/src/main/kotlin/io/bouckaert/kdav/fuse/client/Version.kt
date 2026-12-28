package io.bouckaert.kdav.fuse.client

import java.time.Instant

/**
 * What the server says about a file that we have just changed. Older servers do not say when it was [modified], or not
 * [exactly][isExact].
 */
internal class Version(
    val etag: String?,
    val modified: Instant?,
    val isExact: Boolean,
)
