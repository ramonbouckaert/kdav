package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path

/** Small pieces of data that files and directories have besides their content, by name. */
internal interface ExtendedAttributes {
    fun names(path: Path): List<String>

    /** Null if there is no such attribute. */
    fun read(path: Path, name: String): ByteArray?

    /** Gives the attribute this [value], all at once, or removes it if that is null. */
    fun replace(path: Path, name: String, value: ByteArray?)
}
