package io.bouckaert.kdav.protocol.property.file

import io.bouckaert.kdav.protocol.http.parseHttpDate
import io.bouckaert.kdav.protocol.property.MODIFIED
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * An extension of ownCloud and Nextcloud that many clients know. It says when the file in an upload was last changed.
 * The answer has the same header if the server has kept that.
 */
internal const val OC_MTIME = "X-OC-Mtime"

/**
 * The same as kdav's own property [MODIFIED], in its format. An upload can have this rather than [OC_MTIME], which has
 * only seconds from most clients. The answers of kdav say with it when a file was modified, whatever the client sent.
 */
internal const val KDAV_MTIME = "X-KDAV-Mtime"

/**
 * The same as `If-Unmodified-Since`, but with an exact time in the format of [MODIFIED]. Folders have no ETag, and the
 * seconds of HTTP cannot tell whether one has changed right after a client has looked into it.
 */
internal const val KDAV_UNMODIFIED_SINCE = "X-KDAV-If-Unmodified-Since"

private val unixTime = Regex("""(\d{1,14})(?:\.(\d+))?""")

/** As seconds, this is in the year 5138, and as milliseconds in 1973. PhotoSync can be set to send either. */
private const val FIRST_IN_MILLISECONDS = 100_000_000_000

/** Java makes 1970 out of everything before this, and 2262 out of everything after it. */
private val storable = Instant.EPOCH..Instant.ofEpochSecond(0, Long.MAX_VALUE)

/** Clients that do not know the time send the start of 1970, or on Windows of 1601. Time zones can make it later. */
private val Instant.isKnown: Boolean get() = this > Instant.EPOCH + Duration.ofDays(1) && this in storable

/**
 * When a file was last changed, in the way of [OC_MTIME]. Null if it is invalid or the client does not know. Seconds
 * can have a fraction, as in ownCloud's own server.
 */
internal fun parseUnixTime(text: String): GivenTime? {
    val (whole, fraction) = unixTime.matchEntire(text.trim())?.destructured ?: return null
    val number = whole.toLong()
    val nanoseconds = fraction.take(9).padEnd(9, '0').toLong()
    val given = when {
        number >= FIRST_IN_MILLISECONDS -> GivenTime(Instant.ofEpochMilli(number), ChronoUnit.MILLIS)
        fraction.isEmpty() -> GivenTime(Instant.ofEpochSecond(number), ChronoUnit.SECONDS)
        else -> GivenTime(Instant.ofEpochSecond(number, nanoseconds), ChronoUnit.NANOS)
    }
    return given.takeIf { it.time.isKnown }
}

/** The same, in the way of HTTP. */
internal fun parseFileDate(text: String): GivenTime? =
    parseHttpDate(text.trim())?.takeIf { it.isKnown }?.let { GivenTime(it, ChronoUnit.SECONDS) }

/** The same, in the way of RFC 3339. Clients that use this know the time, so it can also be the start of 1970. */
internal fun parseExactTime(text: String): GivenTime? = try {
    OffsetDateTime.parse(text.trim()).toInstant().takeIf { it in storable }?.let { GivenTime(it, ChronoUnit.NANOS) }
} catch (_: DateTimeParseException) {
    null
}

/** When the file in this upload was last changed, or null if the client does not say. The most exact one counts. */
internal val Headers.fileTime: GivenTime? get() = updateTime ?: get(HttpHeaders.Date)?.let(::parseFileDate)

/** The same if this has only a part of the file. Then `Date` is just when the client has sent it. */
internal val Headers.updateTime: GivenTime?
    get() = get(KDAV_MTIME)?.let(::parseExactTime) ?: get(OC_MTIME)?.let(::parseUnixTime)

/** Whether [resource] has the time that the client asked for in [OC_MTIME]. */
internal fun Headers.isKeptBy(resource: Resource): Boolean =
    get(OC_MTIME)?.let(::parseUnixTime)?.isTimeOf(resource.modified) == true
