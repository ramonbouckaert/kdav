package io.bouckaert.kdav.protocol.url

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Version

/** The path of the version with this [id] of the file that is or was at [file]. */
internal class VersionPath(val file: ResourcePath, val id: String) {
    /** It ends like the file's own path, because clients can tell from the name what is in a file. */
    val path: ResourcePath get() = ResourcePath(ROOT.segments + id + file.segments)

    companion object {
        /** Every version is beneath this. It is not a resource itself, and no collection lists it. */
        val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "versions"))

        /** What [path] stands for, or null if it cannot be the path of a version. */
        fun parse(path: ResourcePath): VersionPath? {
            if (!path.isWithin(ROOT) || path.segments.size < ROOT.segments.size + 2) return null
            val (id) = path.segments.drop(ROOT.segments.size)
            return VersionPath(ResourcePath(path.segments.drop(ROOT.segments.size + 1)), id)
        }
    }
}

/** Every version of the file that has the one at [path], from old to new. Empty if there is no such version. */
internal suspend fun ResourceStore.versions(path: VersionPath): List<Version> = versions(path.file, path.id)

internal suspend fun ResourceStore.version(path: VersionPath): Version? = versions(path).find { it.id == path.id }
