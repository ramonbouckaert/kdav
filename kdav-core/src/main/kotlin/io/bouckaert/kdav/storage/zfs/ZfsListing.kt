package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.OpenListing
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.Path

/** Reads a [directory]. If that fails, it is always with an `IOException`, unlike with Java's own stream. */
internal class ZfsListing(directory: Path) : OpenListing {
    private val stream = Files.newDirectoryStream(directory)
    private val paths = stream.iterator()

    override fun next(): Path? = try {
        if (paths.hasNext()) paths.next() else null
    } catch (e: DirectoryIteratorException) {
        throw e.cause!! // the IOException that it is about
    }

    override fun close() = stream.close()

    companion object {
        /** The paths of everything in [directory]. */
        fun all(directory: Path): List<Path> =
            ZfsListing(directory).use { listing -> generateSequence { listing.next() }.toList() }
    }
}
