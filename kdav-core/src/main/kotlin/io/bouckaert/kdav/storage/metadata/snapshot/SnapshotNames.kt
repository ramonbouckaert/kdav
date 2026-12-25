package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** The names of the snapshots that kdav makes. They are [prefix] and the time. */
internal class SnapshotNames(private val prefix: String) {
    /** A pattern for the names of these snapshots. */
    val pattern: String = "$prefix*"

    /** The name of a snapshot that is [made] at this time. */
    fun at(made: Instant): SnapshotName = timeFormat.format(made).let { SnapshotName(prefix + it, it, made) }

    /** The name that has this [time] in it, or null if kdav cannot have written that. */
    fun at(time: String): SnapshotName? = parseTime(time)?.let { SnapshotName(prefix + time, time, it) }

    /** Null if [label], which fits the [pattern], is not a name that kdav gives. */
    fun parse(label: String): SnapshotName? = at(label.removePrefix(prefix))

    companion object {
        /** What the names start with, except in tests. */
        const val PREFIX = "kdav-sync-"

        /** A pattern for the time in a name. */
        const val TIME = """\d{8}T\d{6}\.\d{6}Z"""

        private val timeFormat = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss.SSSSSS'Z'").withZone(ZoneOffset.UTC)!!

        private fun parseTime(time: String): Instant? = try {
            timeFormat.parse(time, Instant::from)
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
