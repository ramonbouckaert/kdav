package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path

/** A directory that is being read, for as long as this is open. */
internal interface OpenListing : AutoCloseable {
    /** The path of something else in the directory, or null if that was all. */
    fun next(): Path?
}
