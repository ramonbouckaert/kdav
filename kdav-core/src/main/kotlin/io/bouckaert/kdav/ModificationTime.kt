package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.fromHttpToGmtDate
import java.time.Duration
import java.time.Instant
import javax.xml.namespace.QName

/**
 * An extension of ownCloud and Nextcloud that many clients know. It says when the file in an upload was last changed.
 * The answer has the same header if the server has kept that.
 */
internal const val OC_MTIME = "X-OC-Mtime"

/** Sets the same time later. Clients of ownCloud and Nextcloud use this, but no property can be read by this name. */
internal val LAST_MODIFIED: QName = dav("lastmodified")

/** Windows sets this when it copies a file. */
private val WINDOWS_LAST_MODIFIED = QName("urn:schemas-microsoft-com:", "Win32LastModifiedTime")

private val unixTime = Regex("""(\d{1,14})(?:\.\d+)?""")

/** As seconds, this is in the year 5138, and as milliseconds in 1973. PhotoSync can be set to send either. */
private const val FIRST_IN_MILLISECONDS = 100_000_000_000

/** Clients that do not know the time send the start of 1970, or on Windows of 1601. Time zones can make it later. */
private val earliest = Instant.EPOCH + Duration.ofDays(1)

/** The time in an HTTP header, or null if it is invalid. */
internal fun parseHttpDate(text: String): Instant? =
    runCatching { Instant.ofEpochMilli(text.fromHttpToGmtDate().timestamp) }.getOrNull()

private fun parseUnixTime(text: String): Instant? {
    val number = unixTime.matchEntire(text.trim())?.groupValues?.get(1)?.toLong() ?: return null
    val time = if (number < FIRST_IN_MILLISECONDS) Instant.ofEpochSecond(number) else Instant.ofEpochMilli(number)
    return time.takeIf { it > earliest }
}

private fun parseFileDate(text: String): Instant? = parseHttpDate(text.trim())?.takeIf { it > earliest }

/** When the file in this upload was last changed, or null if the client does not say. */
internal val Headers.fileTime: Instant?
    get() = get(OC_MTIME)?.let(::parseUnixTime) ?: get(HttpHeaders.Date)?.let(::parseFileDate)

/** Whether [resource] has the time that the client asked for in [OC_MTIME]. */
internal fun Headers.isKeptBy(resource: Resource): Boolean =
    get(OC_MTIME)?.let(::parseUnixTime)?.epochSecond == resource.modified.epochSecond

/** The time that this gives to a file, or null if it does not set one or the value is invalid. */
internal val PropertyChange.fileTime: Instant?
    get() = when (name) {
        LAST_MODIFIED -> value?.textContent?.let { parseUnixTime(it) ?: parseFileDate(it) }
        WINDOWS_LAST_MODIFIED -> value?.textContent?.let(::parseFileDate)
        else -> null
    }

/** The time that these changes give to a file, or null if they do not change it. */
internal val List<PropertyChange>.fileTime: Instant? get() = mapNotNull { it.fileTime }.lastOrNull()
