package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import java.nio.file.Path

/** Collects what goes wrong with some resources, so that work on the others can go on. */
internal class Failures(private val files: ResourceFiles, private val fileSystem: FileSystem) {
    private val found = LinkedHashMap<ResourcePath, ResourceFailure>()
    val all: List<ResourceFailure> get() = found.values.toList()

    fun isEmpty(): Boolean = found.isEmpty()

    /** Only the first failure of a resource counts, because an answer can have each only once. */
    operator fun plusAssign(failure: ResourceFailure) {
        found.putIfAbsent(failure.path, failure)
    }

    /** Runs [block], adding any failure as one of [entry], which is at [path] or going there. */
    inline fun collect(entry: Entry, path: Path = entry.path, block: () -> Unit) {
        val cause = fileSystem.failureOf(block) ?: return
        this += ResourceFailure(files.pathOf(path), entry.isDirectory, cause)
    }

    /**
     * Runs [block], which is about a symlink or special file at [path]. That is not a resource, so any failure is added
     * as one of the collection that it is in.
     */
    inline fun collectOther(path: Path, block: () -> Unit) {
        val cause = fileSystem.failureOf(block) ?: return
        this += ResourceFailure(files.pathOf(path.parent), isCollection = true, cause)
    }

    /** Fails with the first failure, if there is one. This is for what has to be done to everything or nothing. */
    fun requireNone() {
        found.values.firstOrNull()?.let { throw MemberException(it) }
    }
}
