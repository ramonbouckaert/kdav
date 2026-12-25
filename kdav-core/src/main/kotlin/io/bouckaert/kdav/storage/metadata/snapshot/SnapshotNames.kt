package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** The names of the snapshots that kdav makes. They are [prefix] and the time. */
internal class SnapshotNames(private val prefix: String = "kdav-sync-") {
    /** A pattern for the names of these snapshots. */
    val pattern: String = "$prefix*"

    /** The name of a snapshot that is made at this [time]. */
    fun at(time: String = now()): SnapshotName = parse(prefix + time)

    fun parse(label: String): SnapshotName = SnapshotName(label, time = label.removePrefix(prefix))

    private fun now() = timeFormat.format(Instant.now())

    companion object {
        /** A pattern for the time in a name. */
        const val TIME = """\d{8}T\d{6}\.\d{6}Z"""

        private val timeFormat = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss.SSSSSS'Z'").withZone(ZoneOffset.UTC)!!

        /** Null if [time] is not one that kdav has written. */
        fun parseTime(time: String): Instant? = try {
            timeFormat.parse(time, Instant::from)
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
