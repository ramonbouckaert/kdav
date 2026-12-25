package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.Versions
import io.bouckaert.kdav.storage.filesystem.Entry

/** Knows the versions of files (RFC 3253). */
internal interface FileVersions {
    /** Null if there are none of [file]. */
    fun of(file: Entry): Versions?

    /**
     * The [version] with this ID of the file that was at [path] when it was made. Fails if there is no such version, or
     * if the user may not read it.
     */
    fun readable(path: ResourcePath, version: String): ReadableVersion
}
