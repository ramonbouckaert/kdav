package io.bouckaert.kdav.storage

/** A place in the order of a collection's members (RFC 3648). */
public sealed interface Position {
    public data object First : Position

    public data object Last : Position

    /** Directly before the member called [name]. */
    public data class Before(public val name: String) : Position

    /** Directly after the member called [name]. */
    public data class After(public val name: String) : Position
}

/** Asks for the member called [name] to be moved to [position]. */
public data class Placement(public val name: String, public val position: Position)
