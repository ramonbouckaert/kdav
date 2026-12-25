package io.bouckaert.kdav.storage

/**
 * Keeps versions of files (RFC 3253).
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface VersionStore {
    /**
     * All versions of the file that had the [version] with this ID when it was at [path], from old to new. It can have
     * been deleted since. Empty if there is no such version.
     */
    public suspend fun versions(path: ResourcePath, version: String): List<Version>

    /**
     * Keeps the present state of a file as a new version, which puts the file under version control if it was not.
     * [isWanted] is called like a `check`, and if it returns false this does nothing and returns null.
     */
    public suspend fun addVersion(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        isWanted: (Resource) -> Boolean,
    ): Version?

    /**
     * Gives a file the content and properties of the [version] with this ID, which is its current one from then on.
     * Fails unless the file is checked in and has that version. If this fails, nothing has changed.
     */
    public suspend fun restoreVersion(
        path: ResourcePath,
        version: String,
        lockTokens: Set<String> = emptySet(),
        check: (Resource) -> Unit,
    ): Resource
}
