package io.bouckaert.kdav.protocol.property.file

import java.time.Instant
import java.time.temporal.ChronoUnit

/** A [time] that a client gives to a file, which it knows only to this [unit]. */
internal class GivenTime(val time: Instant, private val unit: ChronoUnit) {
    /** Whether a file that was [modified] then has this time already, as far as the client can tell. */
    fun isTimeOf(modified: Instant): Boolean = modified.truncatedTo(unit) == time
}
