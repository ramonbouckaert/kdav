package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Offset
import io.bouckaert.kdav.storage.filesystem.Entry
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
     * Sets the modification time to [time], in whole seconds because clients see no more than that. The rest is random:
     * entity tags and sync need a different time for different content, and clients can send the same one.
     */
    fun setModified(path: Path, time: Instant)
}
