package io.bouckaert.kdav.storage

import kotlinx.coroutines.flow.Flow

/** Notices changes in collections when they happen, even those that other programs make. */
public interface WatchStore {
    /**
     * Runs [use] with a flow that emits whenever something may have changed in the collection at [path]. Everything
     * that happens from when [use] is called counts. The flow does not say what has changed, and changes in quick
     * succession count as one. It ends when the user may not read the collection any more, or when that is not at
     * [path] any more, but this can take a while to be noticed.
     *
     * This is about which members there are, and about their content and properties. It leaves out what happens in the
     * collections among them, and changes to a file through a path that is not in this collection.
     */
    public suspend fun watch(path: ResourcePath, use: suspend (changes: Flow<Unit>) -> Unit)
}
