package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.storage.metadata.format.Format

/** One thing that can be recorded about a resource. It is an extended attribute of the resource's file or directory. */
internal class Field<T : Any>(
    /** The name of the attribute, without `user.`, the namespace that Linux has for these. */
    val name: String,
    private val format: Format<T>,
    /** How many bytes there is room for. */
    private val maxSize: Int = Int.MAX_VALUE,
    /** Whether a copy of the resource gets this, and loses its own if it is overwritten. */
    val isCopied: Boolean = true,
    /** Whether this belongs to a version of a file, like the content. */
    val isVersioned: Boolean = false,
) {
    /** Null if there is no room for [value], or it could not be read back. */
    fun write(value: T): ByteArray? = format.write(value)?.takeIf { it.size <= maxSize }

    fun hasRoomFor(value: T): Boolean = write(value) != null

    /** Null if [content] is not something that kdav understands. If it is damaged, this can also fail. */
    fun read(content: ByteArray): T? = format.read(content)
}
