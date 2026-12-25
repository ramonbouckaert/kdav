package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.filesystem.SNAPSHOT_DIRECTORY
import java.util.UUID

/** Names in the file system that no resource can have. */
internal object ReservedNames {
    private const val UPLOAD_PREFIX = RESERVED_PREFIX + "upload-"

    operator fun contains(name: String): Boolean = name == SNAPSHOT_DIRECTORY || name.startsWith(RESERVED_PREFIX)

    /** A new name for something that is not finished yet, or on its way out. */
    fun temporary(): String = UPLOAD_PREFIX + UUID.randomUUID()
}
