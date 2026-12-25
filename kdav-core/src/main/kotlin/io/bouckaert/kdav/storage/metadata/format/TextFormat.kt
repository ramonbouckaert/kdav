package io.bouckaert.kdav.storage.metadata.format

internal object TextFormat : Format<String> {
    override fun write(value: String): ByteArray = value.toByteArray()

    override fun read(content: ByteArray): String = content.decodeToString()
}
