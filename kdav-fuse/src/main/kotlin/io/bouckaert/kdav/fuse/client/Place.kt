package io.bouckaert.kdav.fuse.client

/** Where new content goes in a file. */
internal sealed interface Place {
    /** After this many bytes. If the file is shorter, the server fills the gap with zeros. */
    data class At(val offset: Long) : Place

    /** At the end. Only the server knows where that is, because other computers can add to the file too. */
    data object End : Place
}
