package io.bouckaert.kdav.protocol.lock

import java.time.Duration

/** Long enough for any client that refreshes its locks, while an abandoned lock still goes away. */
private val maxTimeout = Duration.ofDays(7)
private val defaultTimeout = Duration.ofHours(1)
private val timeoutSeconds = Regex("Second-([0-9]+)", RegexOption.IGNORE_CASE)

/** The first usable value in a Timeout header, which lists what the client wants in order of preference. */
internal fun parseTimeout(header: String?): Duration = header.orEmpty().split(',').firstNotNullOfOrNull { value ->
    val type = value.trim()
    if (type.equals("Infinite", ignoreCase = true)) {
        maxTimeout
    } else {
        timeoutSeconds.matchEntire(type)?.let { match ->
            val seconds = match.groupValues[1].toLongOrNull() ?: Long.MAX_VALUE
            Duration.ofSeconds(seconds.coerceIn(1, maxTimeout.toSeconds()))
        }
    }
} ?: defaultTimeout
