package io.bouckaert.kdav.storage.engine

import io.bouckaert.kdav.AccessRule
import io.bouckaert.kdav.storage.BindingStore
import io.bouckaert.kdav.storage.CollectionStore
import io.bouckaert.kdav.storage.ContentStore
import io.bouckaert.kdav.storage.CopyStore
import io.bouckaert.kdav.storage.Housekeeping
import io.bouckaert.kdav.storage.LockStore
import io.bouckaert.kdav.storage.MoveStore
import io.bouckaert.kdav.storage.PermissionStore
import io.bouckaert.kdav.storage.PropertyStore
import io.bouckaert.kdav.storage.RedirectStore
import io.bouckaert.kdav.storage.ResourceReader
import io.bouckaert.kdav.storage.SyncStore
import io.bouckaert.kdav.storage.WatchStore
import io.bouckaert.kdav.storage.engine.collection.FileCollectionStore
import io.bouckaert.kdav.storage.engine.collection.RecordedOrdering
import io.bouckaert.kdav.storage.engine.content.FileContentStore
import io.bouckaert.kdav.storage.engine.content.InPlaceUpdates
import io.bouckaert.kdav.storage.engine.file.AllowedPaths
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.hidden.Disposal
import io.bouckaert.kdav.storage.engine.hidden.Housekeeper
import io.bouckaert.kdav.storage.engine.hidden.Leftovers
import io.bouckaert.kdav.storage.engine.hidden.TrackedPlaces
import io.bouckaert.kdav.storage.engine.lock.FileLockStore
import io.bouckaert.kdav.storage.engine.lock.LockRecords
import io.bouckaert.kdav.storage.engine.lock.RecordedLockTransfer
import io.bouckaert.kdav.storage.engine.lock.RecordedLocks
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.FileUpdates
import io.bouckaert.kdav.storage.engine.part.HiddenPlaces
import io.bouckaert.kdav.storage.engine.part.LockTransfer
import io.bouckaert.kdav.storage.engine.part.MemberOrdering
import io.bouckaert.kdav.storage.engine.part.ResourceCreator
import io.bouckaert.kdav.storage.engine.part.ResourceDescriber
import io.bouckaert.kdav.storage.engine.part.ResourceLocks
import io.bouckaert.kdav.storage.engine.resource.FileDescriber
import io.bouckaert.kdav.storage.engine.resource.FilePermissionStore
import io.bouckaert.kdav.storage.engine.resource.FilePropertyStore
import io.bouckaert.kdav.storage.engine.resource.FileRedirectStore
import io.bouckaert.kdav.storage.engine.resource.FileResourceReader
import io.bouckaert.kdav.storage.engine.resource.HiddenResourceCreator
import io.bouckaert.kdav.storage.engine.sync.SnapshotSyncStore
import io.bouckaert.kdav.storage.engine.tree.CopyPlacement
import io.bouckaert.kdav.storage.engine.tree.FileBindingStore
import io.bouckaert.kdav.storage.engine.tree.FileCopyStore
import io.bouckaert.kdav.storage.engine.tree.FileMoveStore
import io.bouckaert.kdav.storage.engine.tree.Removal
import io.bouckaert.kdav.storage.engine.tree.Renaming
import io.bouckaert.kdav.storage.engine.tree.TreeCopier
import io.bouckaert.kdav.storage.engine.watch.DirectoryWatchStore
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.AttributeMetadataStore
import io.bouckaert.kdav.storage.metadata.MetadataStore

/**
 * What a store has for each [user], put together. This is the only place that knows which class does what: the parts
 * know each other by their interfaces.
 */
internal class UserParts(shared: SharedParts, fileSystem: FileSystem, user: String?, rules: List<AccessRule>?) {
    private val files = ResourceFiles(shared.root, fileSystem)
    private val allowed = AllowedPaths(files, rules)
    private val session = Session(shared.dispatcher, fileSystem)
    private val coordinator = Coordinator(files, shared.mutexes)
    private val metadata: MetadataStore = AttributeMetadataStore(fileSystem.attributes, fileSystem)

    private val lockRecords = LockRecords(files, metadata, coordinator, shared.clock)
    private val locks: ResourceLocks = RecordedLocks(files, metadata, lockRecords, fileSystem, user)
    private val lockTransfer: LockTransfer =
        RecordedLockTransfer(files, fileSystem, metadata, lockRecords, locks)

    private val disposal = Disposal(fileSystem)
    private val hidden: HiddenPlaces = TrackedPlaces(fileSystem, shared.places, disposal)
    private val leftovers = Leftovers(shared.root, session, fileSystem, shared.places, disposal, shared.clock)

    private val ordering: MemberOrdering = RecordedOrdering(files, fileSystem, metadata, locks)
    private val updates: FileUpdates = InPlaceUpdates(files, fileSystem, metadata, hidden, shared.openFiles)

    private val snapshotSync = SnapshotSyncStore(session, files, allowed, fileSystem, metadata, shared.snapshots)

    private val describer: ResourceDescriber = FileDescriber(allowed, fileSystem, metadata, locks, snapshotSync)
    private val creator: ResourceCreator = HiddenResourceCreator(files, fileSystem, ordering, hidden)

    private val removal = Removal(files, allowed, fileSystem, locks, lockTransfer)
    private val renaming = Renaming(files, fileSystem, lockTransfer, removal)
    private val copier = TreeCopier(files, allowed, fileSystem, coordinator, metadata, ordering, removal)
    private val placement = CopyPlacement(
        files, allowed, fileSystem, coordinator, describer, locks, lockTransfer, ordering, updates, removal,
    )

    val reader: ResourceReader = FileResourceReader(
        session, files, allowed, fileSystem, coordinator, shared.openFiles, describer, locks, ordering,
    )
    val content: ContentStore = FileContentStore(
        session, files, allowed, fileSystem, coordinator, describer, metadata, locks, ordering, updates, hidden,
    )
    val properties: PropertyStore =
        FilePropertyStore(session, files, allowed, fileSystem, coordinator, describer, metadata, locks, updates)
    val permissions: PermissionStore =
        FilePermissionStore(session, allowed, fileSystem.permissions, coordinator, describer, locks)
    val collections: CollectionStore = FileCollectionStore(
        session, files, allowed, fileSystem, coordinator, describer, creator, metadata, locks, ordering,
    )
    val redirects: RedirectStore =
        FileRedirectStore(session, files, allowed, coordinator, describer, creator, metadata, locks)
    val bindings: BindingStore = FileBindingStore(
        session, files, allowed, fileSystem, coordinator, describer, locks, lockTransfer, ordering, removal, renaming,
        hidden,
    )
    val copies: CopyStore =
        FileCopyStore(session, files, allowed, fileSystem, describer, ordering, copier, placement, hidden)
    val moves: MoveStore = FileMoveStore(
        session, files, allowed, fileSystem, coordinator, describer, locks, lockTransfer, ordering, updates, removal,
        renaming,
    )
    val lockStore: LockStore = FileLockStore(
        session, files, allowed, fileSystem, coordinator, describer, creator, locks, lockRecords, shared.clock, user,
    )
    val sync: SyncStore = snapshotSync
    val watches: WatchStore = DirectoryWatchStore(session, files, allowed, fileSystem)
    val housekeeping: Housekeeping = Housekeeper(shared.root, session, shared.snapshots, leftovers)
}
