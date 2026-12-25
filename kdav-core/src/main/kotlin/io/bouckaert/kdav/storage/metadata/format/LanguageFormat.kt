package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.xml.isContentLanguage

/** The value of a Content-Language header. */
internal object LanguageFormat : Format<String> {
    override fun write(value: String): ByteArray = value.toByteArray()

    override fun read(content: ByteArray): String? = content.decodeToString().trim().takeIf { isContentLanguage(it) }
}
