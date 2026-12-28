package io.bouckaert.kdav

/** Something that a [User] may do. */
public class AccessRule(
    /**
     * What this allows. [Privilege.Bind] is to add what is at one of the [paths], and [Privilege.Unbind] to remove it.
     * So what counts for these is the path of that, and not of the collection that it is in.
     */
    public val privileges: Set<Privilege>,
    /**
     * Where this allows it: at the paths that this matches as a whole, or if it is null, at all of them.
     *
     * A path is decoded, has names as they are stored, and starts with a slash, which is all there is for the root of
     * the store. That of a collection ends with one too, like `/photos/2026/`. Names can have line breaks in them,
     * which `.` matches only with [RegexOption.DOT_MATCHES_ALL].
     */
    public val paths: Regex? = null,
)
