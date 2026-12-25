package io.bouckaert.kdav.storage

/** Every sync token starts with this, which tells them from lock tokens. */
public const val SYNC_TOKEN_PREFIX: String = "tag:bouckaert.io,2026:kdav-sync/"

/** The state of everything in a collection (RFC 6578). */
public interface Sync {
    /** Stands for the present state. It is a URI, looked up each time, and one state can have several. */
    public val token: String

    /** Whether the collection still has the state that [token] stands for. */
    public fun isCurrent(token: String): Boolean
}
