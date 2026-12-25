package io.bouckaert.kdav.storage

/** What a client has to do to know the state of a collection that [token] stands for. */
public class SyncResult(
    public val changes: List<Change>,
    public val token: String,
    /** False if there is more, which can be asked for with the [token]. */
    public val isComplete: Boolean,
)
