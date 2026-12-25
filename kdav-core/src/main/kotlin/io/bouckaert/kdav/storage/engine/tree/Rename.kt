package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.filesystem.Entry
import java.nio.file.Path

/** What is affected if [source] gets the path [target], which is in [parent]. */
internal class Rename(
    val source: Entry,
    val target: Path,
    val replaced: Entry?,
    val parent: Entry,
) : Coordinator.Affected {
    override val entries = listOfNotNull(source, replaced, parent)
    val replacesFile = replaced != null && !replaced.isDirectory && !source.isDirectory
}
