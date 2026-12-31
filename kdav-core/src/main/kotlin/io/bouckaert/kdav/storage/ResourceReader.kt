package io.bouckaert.kdav.storage

import kotlinx.coroutines.flow.Flow

/** Finds resources, and reads their content. */
public interface ResourceReader {
    public suspend fun find(path: ResourcePath): Resource?

    /** The members of a collection, in order if it is ordered. Fails if it is moved or deleted in the meantime. */
    public suspend fun members(path: ResourcePath): List<Member>

    /**
     * Runs [use] with the members of a collection, in parts. Each part comes as soon as it is known, and this reads
     * only a little more than [use] has taken, so there can be any number of members. If the collection is ordered,
     * they are all in one part, in that order, and otherwise in no particular one. If the collection cannot be read,
     * this fails before [use].
     *
     * Members that are added or removed in the meantime can be among them or not. If the collection itself is moved or
     * deleted, the next part fails, because nobody could tell which members are missing.
     */
    public suspend fun membersInParts(path: ResourcePath, use: suspend (parts: Flow<Part<Member>>) -> Unit)

    public suspend fun open(path: ResourcePath): Content
}
