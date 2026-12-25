package io.bouckaert.kdav.storage

/** The result of a copy or move. */
public class TransferResult(
    /** False if something was replaced. */
    public val created: Boolean,
    public val failures: List<ResourceFailure>,
    /** What is now at the destination, or null if the copy or move did not happen. */
    public val resource: Resource? = null,
)
