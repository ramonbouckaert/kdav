package io.bouckaert.kdav.fuse.client

/** The properties of a file, a folder or a link, as they are read. Null means that the server did not say. */
internal class Properties {
    var isFolder = false

    /** The URL that a link leads to, which can be relative. */
    var target: String? = null
    var size: Long? = null
    var modified: Long? = null
    var etag: String? = null
    var isExecutable = false
    var available: Long? = null
    var used: Long? = null
}

/** This ETag if it is a strong one. Two versions of a file can have the same weak one. */
internal fun String.takeIfStrong(): String? = takeIf { it.startsWith('"') }
