package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import java.io.IOException
import java.nio.file.Path

/** Collects what goes wrong with some resources, so that work on the others can go on. */
internal class Failures(private val files: ResourceFiles, private val fileSystem: FileSystem) {
    private val found = mutableListOf<ResourceFailure>()
    val all: List<ResourceFailure> get() = found

    fun isEmpty(): Boolean = found.isEmpty()

    operator fun plusAssign(failure: ResourceFailure) {
        found += failure
    }

    /** Runs [block], adding any failure as one of [entry], which is at [path] or going there. */
    inline fun collect(entry: Entry, path: Path = entry.path, block: () -> Unit) {
        val cause = try {
            return block()
        } catch (e: StoreException) {
            e
        } catch (e: IOException) {
            StoreException(fileSystem.reasonFor(e), e)
        }
        this += ResourceFailure(files.pathOf(path), entry.isDirectory, cause)
    }

    /** Fails with the first failure, if there is one. This is for what has to be done to everything or nothing. */
    fun requireNone() {
        found.firstOrNull()?.let { throw MemberException(it) }
    }
}
