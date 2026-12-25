package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * The names of the snapshots that kdav makes. Those for sync tokens are [prefix], `sync-` and the time. Those for
 * versions are [prefix], `version-`, the time and the inode number of the file. If that version was an earlier one
 * again, its hash comes last.
 */
internal class SnapshotNames(private val prefix: String = "kdav-") {
    private val syncPrefix = "${prefix}sync-"
    private val versionSyntax = Regex("${Regex.escape(prefix)}version-($TIME)-(([0-9a-f]+)(?:-[0-9a-f]{32})?)")

    /** Patterns for the names of all snapshots that kdav makes, and of only those for sync tokens. */
    val pattern: String = "$prefix*"
    val syncPattern: String = "$syncPrefix*"

    /** The name of a snapshot for a sync token, made at this [time]. */
    fun forSync(time: String = now()): SnapshotName = parse(syncPrefix + time)

    /** The name of a new snapshot for a version of the file with this [inode]. It can be an earlier one, [restored]. */
    fun forVersion(inode: Long, restored: VersionId?): SnapshotName =
        parse("${prefix}version-${now()}-${restored ?: inode.toString(16)}")

    fun parse(label: String): SnapshotName {
        val version = versionSyntax.matchEntire(label)?.groupValues
        val time = version?.get(1) ?: label.removePrefix(syncPrefix)
        return SnapshotName(
            label,
            isForSync = label.startsWith(syncPrefix),
            time,
            inode = version?.get(3)?.toLongOrNull(16),
            restored = version?.get(2)?.let { VersionId.parse(it) },
        )
    }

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
