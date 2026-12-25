package io.bouckaert.kdav.storage.metadata.format

/** How a [Field][io.bouckaert.kdav.storage.metadata.Field] is written in the file system. */
internal interface Format<T : Any> {
    /** Null if [value] could not be read back. */
    fun write(value: T): ByteArray?

    /** Null if [content] is not something that kdav understands. Other programs can write anything. */
    fun read(content: ByteArray): T?
}
