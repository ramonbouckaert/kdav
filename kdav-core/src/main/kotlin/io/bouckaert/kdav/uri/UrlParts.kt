package io.bouckaert.kdav.uri

import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart

private const val REPLACEMENT = '\uFFFD'
private val encodedReplacement = Regex("%EF%BF%BD", RegexOption.IGNORE_CASE)

/**
 * What this part of a URL stands for, or null if it is not encoded as it should be, which includes that it has to be
 * UTF-8. Ktor puts the same character for anything that is not, so that different URLs would mean the same file.
 */
internal fun String.decodeURLPartOrNull(): String? = try {
    // The character is right where the URL itself has it.
    val expected = count { it == REPLACEMENT } + encodedReplacement.findAll(this).count()
    decodeURLPart().takeIf { part -> part.count { it == REPLACEMENT } == expected }
} catch (_: URLDecodeException) {
    null
}
