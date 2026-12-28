package io.bouckaert.kdav.storage.engine.tree

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.TransferResult
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Failures
import io.bouckaert.kdav.storage.engine.operation.changeIfOwner
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.filesystem.FileTree
import io.bouckaert.kdav.storage.metadata.ReservedNames
import java.nio.file.AccessDeniedException
import java.nio.file.Path

/** Puts copies where they are to go. */
internal class CopyPlacement(
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val locks: ResourceLocks,
    private val transfer: LockTransfer,
    private val ordering: MemberOrdering,
    private val updates: FileUpdates,
    private val removal: Removal,
) {
    private val planner = Planner(files, fileSystem)

    /** Makes [target], which [path] leads to, the same as [copy], and uses up the copy. */
    fun place(
        copy: Entry,
        target: Path,
        path: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (existing: Entry?) -> Unit,
    ): TransferResult = coordinator.changeAffected({ planner.plan(copy, target) }) { plan ->
        val existing = fileSystem.entry(target)
        check(existing)
        if (existing == null && plan.isReplacement) throw StoreException(Reason.NameNotAllowed)
        requireToken(copy, existing, target, path, lockTokens)
        ordering.requirePlace(target, position, lockTokens)
        val isAllDone = { result: TransferResult -> result.failures.isEmpty() }
        if (existing != null && !plan.isReplacement) {
            ordering.updating(existing, position, isAllDone) { carryOut(plan, copy, existing, lockTokens) }
        } else {
            ordering.placing(plan.parent, target, copy, position, isDone = isAllDone) {
                carryOut(plan, copy, existing, lockTokens)
            }
        }
    }

    private fun carryOut(plan: Plan, copy: Entry, existing: Entry?, lockTokens: Set<String>): TransferResult {
        val device = plan.parent.device
        val failures = Failures(files, fileSystem)
        for ((_, member) in plan.updated) failures.collect(member) {
            paths.require(member, Privilege.WriteContent, Privilege.WriteProperties)
            if (member.path == plan.target) return@collect // whose locks have been checked
            locks.requireToken(locks.on(member, inherited = emptyList()), files.pathOf(member), lockTokens)
        }
        for ((source, place) in plan.added) requireAllowed(source, place, failures)
        for (removed in plan.removed) removal.findObstacles(removed, device, lockTokens, failures)
        if (failures.isEmpty()) {
            val kept = if (existing != null && plan.isReplacement) locks.at(existing) else emptyList()
            for (removed in plan.removed) removal.delete(removed, device, lockTokens, failures)
            if (failures.isEmpty()) transfer.handOver(kept, copy.path)
        }
        if (failures.isEmpty()) {
            for ((source, member) in plan.updated) failures.collect(member) { overwrite(member, source) }
            for ((source, place) in plan.added) failures.collect(source, place) { add(source, place) }
        }
        val result = if (failures.isEmpty()) describer.describe(files.existing(plan.target)) else null
        return TransferResult(existing == null, failures.all, result)
    }

    /** Checks that everything in [copy] may go where it does if that is moved to [target]. */
    private fun requireAllowed(copy: Entry, target: Path, failures: Failures) {
        if (!paths.isLimited) return
        fun check(member: Entry, place: Path) =
            failures.collect(member, place) { paths.require(place, member.isDirectory, Privilege.Bind) }
        check(copy, target)
        files.forEachWithin(copy) { check(it, target.resolve(copy.path.relativize(it.path))) }
    }

    private fun add(copy: Entry, target: Path) {
        transfer.prepareMove(copy, target, files.existing(target.parent))
        fileSystem.move(copy.path, target)
    }

    /** Makes [existing] the same as [copy]. Its owner and ACL stay, but it is a program only if the copy is. */
    private fun overwrite(existing: Entry, copy: Entry) {
        updates.update(copy, existing)
        if (!existing.isDirectory) {
            changeIfOwner { fileSystem.permissions.setExecutable(existing, copy.isExecutable) }
        }
    }

    /** Copies the file [source] straight over [existing], without a hidden copy. */
    fun placeOver(
        source: Entry,
        existing: Entry,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ): TransferResult = coordinator.change(listOf(source, existing)) {
        val current = fileSystem.entry(existing.path)?.takeIf { it.isSameFile(existing) }
            ?: throw StoreException(Reason.NotPermitted) // it has gone, and cannot be created again
        val currentSource = files.present(source)
        check(describer.describe(currentSource), describer.describe(current))
        locks.requireToken(current, lockTokens)
        ordering.updating(current, position) { overwrite(current, currentSource) }
        TransferResult(false, emptyList(), describer.describe(files.existing(current.path)))
    }

    /** Copying over something changes it, not the collection that it is in, unless it is of another kind. */
    fun requireToken(source: Entry, existing: Entry?, target: Path, path: ResourcePath, lockTokens: Set<String>) {
        if (existing != null && existing.isDirectory == source.isDirectory) {
            return locks.requireToken(existing, lockTokens)
        }
        existing?.let { locks.requirePathToken(it, path, lockTokens) }
        locks.requireToken(files.existing(target.parent), lockTokens)
    }

    /** What has to happen for a copy to take effect at [target], which is in [parent]. */
    private class Plan(val target: Path, val parent: Entry) : Coordinator.Affected {
        /** Copies, and what is already there of the same kind. */
        val updated = mutableListOf<Pair<Entry, Entry>>()
        val removed = mutableListOf<Path>()

        /** Copies, and where they go. */
        val added = mutableListOf<Pair<Entry, Path>>()
        override val entries = mutableListOf(parent)

        /** Whether what is at [target] has to go, because it is not of the same kind as the copy. */
        val isReplacement: Boolean get() = target in removed
    }

    /**
     * Works out what to do with copies. RFC 5842 section 2.3 says that whatever is already at a URL must keep its other
     * URLs, so files are overwritten and not replaced.
     */
    private class Planner(private val files: ResourceFiles, private val tree: FileTree) {
        fun plan(copy: Entry, target: Path): Plan =
            Plan(target, files.existing(target.parent)).also { add(copy, target, it) }

        private fun add(copy: Entry, target: Path, plan: Plan) {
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
            tree.list(directory.path).filterNot { it in ReservedNames }
        } catch (_: AccessDeniedException) {
            null
        }
    }
}
