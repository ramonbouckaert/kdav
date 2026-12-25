package io.bouckaert.kdav.storage.engine.sync

import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotNames
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Says which state of a collection a client knows. Its string form is the token that the client gets, a URI. That has
 * nothing in it that XML needs escaped, in case a client forgets to.
 */
internal class SyncToken(
    /** The time in the name of the snapshot that has this state. */
    val snapshot: String,
    /** The collection's inode number in that snapshot. It stops the token from working for another collection. */
    val collection: Long,
    /** Set if the client does not know everything about this state yet. */
    val progress: Progress? = null,
) {
    /**
     * The client knows the state in the snapshot [base], or nothing if that is null, and all changes since then to
     * members up to the one at [last]. Members are in the order that [Comparison] has them in.
     */
    class Progress(val base: String?, val last: List<String>)

    override fun toString(): String = buildString {
        append(SYNC_TOKEN_PREFIX).append(snapshot).append('/').append(collection.toString(16))
        if (progress != null) {
            append('?')
            if (progress.base != null) append("from=").append(progress.base).append(';')
            append("after=").append(progress.last.joinToString("/") { encode(it) })
        }
    }

    companion object {
        private const val TIME = SnapshotNames.TIME
        private const val PROGRESS = """(?:from=($TIME);)?after=([^;]+)"""
        private val syntax = Regex("""${Regex.escape(SYNC_TOKEN_PREFIX)}($TIME)/([0-9a-f]{1,15})(?:\?$PROGRESS)?""")

        /** Null if [text] cannot be a token. */
        fun parse(text: String): SyncToken? {
            val (snapshot, collection, base, last) = syntax.matchEntire(text)?.destructured ?: return null
            val names = try {
                last.split('/').map { URLDecoder.decode(it, Charsets.UTF_8) }
            } catch (_: IllegalArgumentException) {
                return null
            }
            val progress = if (last.isEmpty()) null else Progress(base.ifEmpty { null }, names)
            return SyncToken(snapshot, collection.toLong(16), progress)
        }

        /** Java's encoder is for forms, where a space is a plus sign. */
        private fun encode(name: String) = URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")
    }
}
