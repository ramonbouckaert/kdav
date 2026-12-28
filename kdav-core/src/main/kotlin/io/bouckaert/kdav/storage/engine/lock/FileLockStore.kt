package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.LockResult
import io.bouckaert.kdav.storage.LockStore
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Failures
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.ResourceCreator
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FileSystem
import java.time.Duration
import java.time.InstantSource
import java.util.UUID

/** Records locks with the files and directories that they are taken out on, for [user]. */
internal class FileLockStore(
    private val session: Session,
    private val files: ResourceFiles,
    private val paths: AllowedPaths,
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val creator: ResourceCreator,
    private val locks: ResourceLocks,
    private val records: LockRecords,
    private val clock: InstantSource,
    private val user: String?,
) : LockStore {
    override suspend fun lock(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String>,
        position: Position?,
        check: (Resource?) -> Unit,
    ): LockResult = session.io {
        coordinator.changeLocks {
            val existing = files.find(path)
            check(existing?.let { describer.describe(it) })
            if (existing != null) lockExisting(existing, path, request)
            else lockNew(path, request, lockTokens, position)
        }
    }

    private fun lockExisting(entry: Entry, path: ResourcePath, request: LockRequest): LockResult {
        paths.require(entry, Privilege.WriteContent)
        requireCompatible(locks.on(entry), request.isExclusive, path)
        if (request.isInfinite && entry.isDirectory) includeMembers(entry, request)
        val lock = newLock(files.pathOf(entry), entry.isDirectory, request)
        records.write(entry.path, records.countingFor(entry) + lock)
        return LockResult(false, lock, describer.describe(entry))
    }

    /**
     * Checks that nothing in [directory] rules out a lock on all of it, which would keep others from using what is at
     * paths where the user may not write, and prepares files with other paths.
     */
    private fun includeMembers(directory: Entry, request: LockRequest) {
        val shared = mutableListOf<Entry>()
        files.forEachWithin(directory) { member ->
            if (member.isShared) shared += member
            requirePossible(member) {
                paths.require(member, Privilege.WriteContent)
                requireCompatible(locks.on(member, inherited = emptyList()), request.isExclusive, files.pathOf(member))
            }
        }
        for (file in shared) requirePossible(file) { records.addPath(file, files.pathOf(file)) }
    }

    /** Runs [block], reporting any failure as one of [member]. */
    private inline fun requirePossible(member: Entry, block: () -> Unit) {
        val failures = Failures(files, fileSystem)
        failures.collect(member, block = block)
        failures.requireNone()
    }

    private fun lockNew(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String>,
        position: Position?,
    ): LockResult {
        val target = files.newMember(path)
        paths.require(target, isDirectory = false, Privilege.Bind)
        val parent = files.existing(target.parent)
        requireCompatible(locks.passedOnBy(parent), request.isExclusive, path)
        locks.requireToken(parent, lockTokens)
        val lock = newLock(files.pathOf(target), false, request)
        creator.createFile(target, parent, position) { records.write(it, listOf(lock)) }
        return LockResult(true, lock, describer.describe(files.existing(target)))
    }

    private fun newLock(path: ResourcePath, isCollection: Boolean, request: LockRequest) = Lock(
        token = "urn:uuid:${UUID.randomUUID()}",
        root = path,
        isRootCollection = isCollection,
        isExclusive = request.isExclusive,
        isInfinite = request.isInfinite,
        owner = request.owner,
        creator = user,
        expires = clock.instant() + request.timeout,
        remaining = request.timeout,
    )

    override suspend fun refreshLock(path: ResourcePath, token: String, timeout: Duration): Boolean =
        update(path, token, timeout)

    override suspend fun unlock(path: ResourcePath, token: String): Boolean = update(path, token, timeout = null)

    /** Restarts the lock with this [timeout], or removes it if that is null. */
    private suspend fun update(path: ResourcePath, token: String, timeout: Duration?): Boolean = session.io {
        coordinator.changeLocks {
            val lock = files.find(path)?.let { locks.on(it) }.orEmpty().find { it.token == token }
            if (lock != null && lock.creator != user) throw StoreException(Reason.Forbidden)
            val root = lock?.let { files.find(it.root) }
            if (root == null) return@changeLocks false
            // Removing a lock is always possible, because it only gives the paths back to others.
            if (timeout != null) requireAllowed(root, lock)
            records.update(root, token, timeout)
            true
        }
    }

    /**
     * Fails if the [lock] on [root] covers any path where the user may not write, and so could not lock now. They may
     * have been able to when they took out the lock, or have created the file with it.
     */
    private fun requireAllowed(root: Entry, lock: Lock) {
        paths.require(root, Privilege.WriteContent)
        if (paths.isLimited && lock.isInfinite) {
            files.forEachWithin(root) { paths.require(it, Privilege.WriteContent) }
        }
    }
}
