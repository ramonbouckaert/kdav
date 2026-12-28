package io.bouckaert.kdav.fuse.client

import java.time.Instant

/** The properties of a file, a folder or a link, as they are read. Null means that the server did not say. */
internal class Properties {
    var isFolder = false

    /** The URL that a link leads to, which can be relative. */
    var target: String? = null
    var size: Long? = null

    /** When it was modified, as HTTP writes it. That has only seconds. */
    var lastModified: String? = null

    /** The same exactly, if the server knows that property. */
    var exactlyModified: Instant? = null
    val modified: Instant? get() = exactlyModified ?: lastModified?.let(::parseDate)
    var etag: String? = null
    var isExecutable = false
    var available: Long? = null
    var used: Long? = null
}

/** This ETag if it is a strong one. Two versions of a file can have the same weak one. */
internal fun String.takeIfStrong(): String? = takeIf { it.startsWith('"') }
