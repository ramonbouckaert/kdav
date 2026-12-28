package io.bouckaert.kdav.compression

/** What an [Encoder] should do when it has read everything that there is at the moment. */
public enum class Step {
    /** Wait for more, because that can be compressed better together. */
    Continue,

    /** Write so much that all of it can be read, although there will be more. */
    Flush,

    /** Write the end. */
    Finish,
}
