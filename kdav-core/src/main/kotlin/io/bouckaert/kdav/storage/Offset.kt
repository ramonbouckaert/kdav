package io.bouckaert.kdav.storage

/** Where content goes in a file that keeps the rest of what is in it. */
public sealed interface Offset {
    /**
     * How many bytes are before the content, in a file that has [size] bytes so far. If that is more than there are,
     * those in between become zeros.
     */
    public fun of(size: Long): Long

    /** This many [bytes] after the start of the file. */
    public data class FromStart(public val bytes: Long) : Offset {
        override fun of(size: Long): Long = bytes
    }

    /** This many [bytes] before the end of the file, or at the start if it has fewer. With none, it gets longer. */
    public data class FromEnd(public val bytes: Long) : Offset {
        override fun of(size: Long): Long = (size - bytes).coerceAtLeast(0)
    }
}
