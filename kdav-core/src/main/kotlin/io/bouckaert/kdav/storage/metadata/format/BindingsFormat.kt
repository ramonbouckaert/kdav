package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.storage.ResourcePath

/** Plain text, with a path on each line. */
internal object BindingsFormat : Format<List<ResourcePath>> {
    override fun write(value: List<ResourcePath>): ByteArray = value.joinToString("\n") { encodePath(it) }.toByteArray()

    override fun read(content: ByteArray): List<ResourcePath> =
        content.decodeToString().lines().map { decodePath(it) }
}
