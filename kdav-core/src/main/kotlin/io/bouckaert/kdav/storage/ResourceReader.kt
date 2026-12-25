package io.bouckaert.kdav.storage

/** Finds resources, and reads their content. */
public interface ResourceReader {
    public suspend fun find(path: ResourcePath): Resource?

    /** The members of a collection, in order if it is ordered. */
    public suspend fun members(path: ResourcePath): List<Member>

    public suspend fun open(path: ResourcePath): Content
}
