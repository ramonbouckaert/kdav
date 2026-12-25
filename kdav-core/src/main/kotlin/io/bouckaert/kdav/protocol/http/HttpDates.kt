package io.bouckaert.kdav.protocol.http

import io.ktor.http.fromHttpToGmtDate
import java.time.Instant

/** The time in an HTTP header, or null if it is invalid. */
internal fun parseHttpDate(text: String): Instant? =
    runCatching { Instant.ofEpochMilli(text.fromHttpToGmtDate().timestamp) }.getOrNull()
