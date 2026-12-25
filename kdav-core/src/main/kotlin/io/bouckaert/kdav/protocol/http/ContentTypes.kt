package io.bouckaert.kdav.protocol.http

import io.ktor.http.ContentType

/** The media type in an HTTP header, or null if it is invalid. */
internal fun parseContentType(text: String): ContentType? = runCatching { ContentType.parse(text) }.getOrNull()
