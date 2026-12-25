package io.bouckaert.kdav.storage.engine.lock

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.LockResult
import io.bouckaert.kdav.storage.LockStore
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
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
    private val fileSystem: FileSystem,
    private val coordinator: Coordinator,
    private val describer: ResourceDescriber,
    private val creator: ResourceCreator,
    private val locks: ResourceLocks,
    private val records: LockRecords,
    private val bindings: BindingRecords,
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
        requireCompatible(request, locks.on(entry), path)
        if (request.isInfinite && entry.isDirectory) includeMembers(entry, request)
        val lock = newLock(files.pathOf(entry), entry.isDirectory, request)
        records.write(entry.path, records.countingFor(entry) + lock)
        return LockResult(false, lock, describer.describe(entry))
    }

    /** Checks that nothing in [directory] rules out a lock on all of it, and prepares files with other paths. */
    private fun includeMembers(directory: Entry, request: LockRequest) {
        val shared = mutableListOf<Entry>()
        files.forEachWithin(directory) { member ->
            if (member.isShared) shared += member
            requirePossible(member) {
                requireCompatible(request, locks.on(member, inherited = emptyList()), files.pathOf(member))
            }
        }
        for (file in shared) requirePossible(file) { bindings.add(file, files.pathOf(file)) }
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
        val parent = files.existing(target.parent)
        requireCompatible(request, locks.passedOnBy(parent), path)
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

    private fun requireCompatible(request: LockRequest, locks: List<Lock>, path: ResourcePath) {
        val conflict = locks.firstOrNull { it.isExclusive || request.isExclusive } ?: return
        throw LockedException(conflict, path, isConflict = true)
    }

    override suspend fun refreshLock(path: ResourcePath, token: String, timeout: Duration): Boolean =
        update(path, token) { it.restarted(timeout) }

    private fun Lock.restarted(timeout: Duration) = Lock(
        token, root, isRootCollection, isExclusive, isInfinite, owner, creator, clock.instant() + timeout, timeout,
    )

    override suspend fun unlock(path: ResourcePath, token: String): Boolean = update(path, token) { null }

    /** Replaces the lock with the result of [change], or removes it if that is null. */
    private suspend fun update(path: ResourcePath, token: String, change: (Lock) -> Lock?): Boolean = session.io {
        coordinator.changeLocks {
            val lock = files.find(path)?.let { locks.on(it) }.orEmpty().find { it.token == token }
            if (lock != null && lock.creator != user) throw StoreException(Reason.Forbidden)
            val root = lock?.let { files.find(it.root) }
            if (root != null) {
                val updated = records.countingFor(root).mapNotNull { if (it.token == token) change(it) else it }
                records.write(root.path, updated)
            }
            root != null
        }
    }
}
