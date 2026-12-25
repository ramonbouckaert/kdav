package io.bouckaert.kdav.uri

import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart

/** What this part of a URL stands for, or null if it is not encoded as it should be. */
internal fun String.decodeURLPartOrNull(): String? = try {
    decodeURLPart()
} catch (_: URLDecodeException) {
    null
}
