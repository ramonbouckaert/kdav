package io.bouckaert.kdav.storage.metadata.snapshot

/**
 * Identifies a version of a file for all time. The [inode] number of the file is a part of it, so that snapshots made
 * for other files need not be looked at.
 */
internal data class VersionId(val inode: Long, val hash: String) {
    override fun toString(): String = "${inode.toString(16)}-$hash"

    companion object {
        private val syntax = Regex("([0-9a-f]{1,15})-([0-9a-f]{32})")

        /** Null if [text] cannot be the ID of a version. */
        fun parse(text: String): VersionId? =
            syntax.matchEntire(text)?.destructured?.let { (inode, hash) -> VersionId(inode.toLong(16), hash) }
    }
}
