package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.storage.engine.part.HiddenPlace
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.filesystem.FileSystem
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
}
