package io.bouckaert.kdav.storage

/** The versions of a file (RFC 3253). */
public class Versions(
    /** From old to new. There is at least one. */
    public val all: List<Version>,
    /** The one that the file was when it was last checked in. */
    public val current: Version,
    /** Whether the file still has the same content and properties as the [current] version. */
    public val isCheckedIn: Boolean,
)
