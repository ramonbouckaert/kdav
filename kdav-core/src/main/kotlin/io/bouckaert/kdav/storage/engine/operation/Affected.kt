package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.filesystem.Entry

/** Everything that a change affects, as it was when it was looked at. */
internal interface Affected {
    val entries: List<Entry>

    /** Whether [other] has the same files and directories. */
    fun isSameAs(other: Affected): Boolean =
        entries.size == other.entries.size && entries.zip(other.entries).all { (a, b) -> a.isSameFile(b) }
}
