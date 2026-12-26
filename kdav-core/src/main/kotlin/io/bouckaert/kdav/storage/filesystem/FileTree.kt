package io.bouckaert.kdav.storage.filesystem

import java.nio.file.Path
import java.util.UUID

/** The files and directories that there are, by their paths. */
internal interface FileTree {
    /** Null if there is nothing at [path], or if it is a symlink or special file. */
    fun entry(path: Path): Entry?

    /** Whether there is anything at [path], even if it is a symlink or special file. */
    fun exists(path: Path): Boolean

    /** The paths of everything in [directory]. */
    fun list(directory: Path): List<Path>

    /** The same one by one, without waiting for all of them. */
    fun read(directory: Path): OpenListing

    /** Opens [directory], for as long as something in it is needed. */
    fun open(directory: Path): OpenDirectory

    /** Returns a function that gives a name in [directory] as it is stored, or as it is if there is no such name. */
    fun storedNames(directory: Entry): (String) -> String

    /** The directories within [directory] where something else is mounted, which can be another dataset. */
    fun mountsWithin(directory: Path): List<Path>

    /**
     * Identifies the file or directory at [path] for all time, even if it is moved. Null if there is nothing there, or
     * if there is no way to find out.
     */
    fun id(path: Path): UUID?

    fun createFile(path: Path)

    fun createDirectory(path: Path)

    /** Gives the [existing] file another path. Unlike [move], this fails if there is already something there. */
    fun link(path: Path, existing: Path)

    /** Moves [source] to [target], all at once. A file or an empty directory that is already there is replaced. */
    fun move(source: Path, target: Path)

    /** Fails if there is nothing at [path], or if it is a directory that is not empty. */
    fun delete(path: Path)

    /** Like [delete], but there can be nothing at [path]. */
    fun deleteIfExists(path: Path)
}
