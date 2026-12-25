package io.bouckaert.kdav.storage

/** A state that a file has had, which never changes. */
public class Version(
    /** Identifies this version for all time. It can be a segment of a path. */
    public val id: String,
    /** Tells people which of the file's versions this is. */
    public val name: String,
    /** The file as it was. The user may at most read it. */
    public val resource: Resource,
    /** The [id] of the version that was changed to make this one, or null if this is the first. */
    public val predecessor: String?,
    /** The [id]s of the versions that have this one as their [predecessor]. */
    public val successors: List<String>,
    /** Whether the file was this version until it was changed, and has not been checked in since. */
    public val isCheckedOut: Boolean,
)
