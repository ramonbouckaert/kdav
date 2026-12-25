package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.metadata.ReservedNames
import java.nio.file.AccessDeniedException
import java.nio.file.Path

/**
 * Works out what to do with copies. RFC 5842 section 2.3 says that whatever is already at a URL must keep its other
 * URLs, so files are overwritten and not replaced.
 */
internal class CopyPlanner(private val files: ResourceFiles, private val tree: FileTree) {
    fun plan(copy: Entry, target: Path): CopyPlan =
        CopyPlan(target, files.existing(target.parent)).also { add(copy, target, it) }

    private fun add(copy: Entry, target: Path, plan: CopyPlan) {
        val existing = tree.entry(target)
        if (existing != null) plan.entries += existing
        val members = existing?.takeIf { it.isDirectory == copy.isDirectory && it.device == copy.device }
            ?.let { if (it.isDirectory) listOrNull(it) else emptyList() }
        if (existing == null || members == null) {
            if (tree.exists(target)) plan.removed.add(target)
            plan.added += copy to target
            return
        }
        plan.updated += copy to existing
        val storedName = tree.storedNames(existing)
        val copies = if (copy.isDirectory) tree.list(copy.path) else emptyList()
        val places = copies.map { target.resolve(storedName(it.fileName.toString())) }
        plan.removed.addAll(members - places.toSet())
        for ((child, place) in copies.zip(places)) add(files.existing(child), place, plan)
    }

    /** The files in [directory], or null if the user may not list them. */
    private fun listOrNull(directory: Entry): List<Path>? = try {
        tree.list(directory.path).filterNot { it.fileName.toString() in ReservedNames }
    } catch (_: AccessDeniedException) {
        null
    }
}
