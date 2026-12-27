package io.bouckaert.kdav.fuse.client

/** What the server says about a file, a folder or a link. */
internal data class Attributes(
    val isFolder: Boolean = false,
    /** Where it leads, if this is a symbolic link. The server calls that a redirect reference (RFC 4437). */
    val target: String? = null,
    /** In bytes. For a link, it is the length of its [target]. */
    val size: Long = 0,
    /** Seconds since the start of 1970. The server does not tell more precisely. */
    val modified: Long = 0,
    /** Stands for exactly this version of a file. Null if the server does not say, as for folders and links. */
    val etag: String? = null,
    val isExecutable: Boolean = false,
) {
    val isFile: Boolean get() = !isFolder && target == null
}
