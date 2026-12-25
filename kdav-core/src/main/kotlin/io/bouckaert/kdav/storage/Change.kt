package io.bouckaert.kdav.storage

/** What happened to a member of a collection, or to something further down. */
public class Change(public val path: ResourcePath, public val isCollection: Boolean, public val kind: Kind) {
    public enum class Kind {
        /** It is new, or has changed. */
        Changed,

        /** There is nothing there any more. If it was a collection, that goes for everything in it too. */
        Removed,

        /** It is a collection, and new or no longer readable, but what happens in it is not reported. */
        NotCovered,
    }
}
