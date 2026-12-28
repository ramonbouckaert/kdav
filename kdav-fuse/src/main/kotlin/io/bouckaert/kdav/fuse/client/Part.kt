package io.bouckaert.kdav.fuse.client

/** A part of a file that has been read, with [length] bytes. */
internal class Part(
    val length: Int,
    /** The version that it is from. Null if the server does not say. */
    val etag: String?,
    /** Whether there is nothing after it. */
    val isEnd: Boolean,
    /** How long the whole file is. Null if the server does not say. */
    val size: Long? = null,
)
