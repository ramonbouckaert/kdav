package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.filesystem.SNAPSHOT_DIRECTORY
import java.nio.file.Path
import java.util.UUID

/** Names in the file system that no resource can have. */
internal object ReservedNames {
    private const val TEMPORARY = RESERVED_PREFIX + "upload-"
    private const val REPLACED = RESERVED_PREFIX + "replaced-"

    operator fun contains(name: String): Boolean = name == SNAPSHOT_DIRECTORY || name.startsWith(RESERVED_PREFIX)

    /** Whether the last name in [path] is one of these. */
    operator fun contains(path: Path): Boolean = path.fileName.toString() in this

    /**
     * A new name for something that kdav makes, until it is finished. Nobody can miss what has such a name: if nobody
     * is working on it, it is rubbish.
     */
    fun temporary(): String = TEMPORARY + UUID.randomUUID()

    fun isTemporary(name: String): Boolean = name.startsWith(TEMPORARY)

    /** A new name for a directory that makes way for something. This could be all there is of it, so it is precious. */
    fun replaced(): String = REPLACED + UUID.randomUUID()

    fun isReplaced(name: String): Boolean = name.startsWith(REPLACED)
}
