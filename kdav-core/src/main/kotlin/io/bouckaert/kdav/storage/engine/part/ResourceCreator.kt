package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.filesystem.Entry
import java.nio.file.Path

/** Creates resources that have something from the start. Nobody else can get at one until `prepare` is done with it. */
internal interface ResourceCreator {
    /** Creates an empty file at [target], in the collection [parent]. */
    fun createFile(target: Path, parent: Entry, position: Position?, prepare: (Path) -> Unit)

    /** Creates a directory at [target], in the collection [parent]. */
    fun createDirectory(target: Path, parent: Entry, position: Position?, prepare: (Path) -> Unit)
}
