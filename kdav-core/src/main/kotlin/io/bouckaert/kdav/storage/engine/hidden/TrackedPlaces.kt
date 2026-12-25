package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.storage.engine.part.HiddenPlace
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.OpenDirectory
import org.slf4j.LoggerFactory
import java.nio.file.Path

/** Gives out places that are in a [register] for as long as they are in use. */
internal class TrackedPlaces(
    private val fileSystem: FileSystem,
    private val register: PlaceRegister,
    private val disposal: Disposal,
) : HiddenPlaces {
    override fun within(directory: Path): HiddenPlace {
        // As the server, because a user can have permission to add to a directory but not to list it.
        val opened = fileSystem.asServer { fileSystem.open(directory) }
        return TrackedPlace(directory, opened, fileSystem, register, disposal)
    }

    /** A place in a [directory] that is kept [opened], so that it does not matter if somebody moves that. */
    private class TrackedPlace(
        directory: Path,
        private val opened: OpenDirectory,
        private val fileSystem: FileSystem,
        private val register: PlaceRegister,
        private val disposal: Disposal,
    ) : HiddenPlace {
        private val name = register.take()

        override val path: Path = directory.resolve(name)

        override fun close() {
            var isEmpty = false
            try {
                isEmpty = opened.use {
                    // The user may have lost the permission for this.
                    fileSystem.asUser { opened.delete(path.fileName) } || disposal.delete(path, opened)
                }
            } finally {
                if (!isEmpty) {
                    register.leftovers.add(path)
                    logger.warn("Could not delete {} yet", path)
                }
                register.release(name)
            }
        }

        private companion object {
            val logger = LoggerFactory.getLogger(TrackedPlace::class.java)!!
        }
    }
}
