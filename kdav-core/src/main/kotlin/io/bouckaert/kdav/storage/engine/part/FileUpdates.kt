package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Schema
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant

/** Changes what is in files without replacing them, which keeps hard links, owners and permissions. */
internal interface FileUpdates {
    /** Gives [existing] the content of [copy], and everything recorded about that which a copy gets. */
    fun update(copy: Entry, existing: Entry)

    /**
     * Fails if there is no room for a copy of [content] beside [target], or in it at the [offset]. Running out while
     * overwriting a file would destroy the old content without storing the new, so this has to be known first.
     */
    fun requireRoom(content: FileChannel, target: Entry, offset: Offset? = null)

    /** Makes [content] all that is in [target], or with an [offset] only what is there. */
    fun replaceContent(content: FileChannel, target: Entry, offset: Offset? = null)

    /** Stops the modification time at a URL going backwards, or staying the same, when its content changes. */
    fun ensureNewer(path: Path, replaced: FileTime)

    /**
     * Sets the modification time to exactly [time]. A client can send the same one for different content, but entity
     * tags and sync need something that differs. So whoever calls this has to give the file a new [Schema.version] too,
     * and do that first.
     */
    fun setModified(path: Path, time: Instant)
}
