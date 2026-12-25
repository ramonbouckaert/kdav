package io.bouckaert.kdav.storage.engine

import io.bouckaert.kdav.storage.BindingStore
import io.bouckaert.kdav.storage.CollectionStore
import io.bouckaert.kdav.storage.ContentStore
import io.bouckaert.kdav.storage.CopyStore
import io.bouckaert.kdav.storage.LockStore
import io.bouckaert.kdav.storage.MoveStore
import io.bouckaert.kdav.storage.PermissionStore
import io.bouckaert.kdav.storage.PropertyStore
import io.bouckaert.kdav.storage.RedirectStore
import io.bouckaert.kdav.storage.ResourceReader
import io.bouckaert.kdav.storage.SyncStore
import io.bouckaert.kdav.storage.VersionStore
import io.bouckaert.kdav.storage.engine.collection.FileCollectionStore
import io.bouckaert.kdav.storage.engine.collection.RecordedOrdering
import io.bouckaert.kdav.storage.engine.content.FileContentStore
import io.bouckaert.kdav.storage.engine.content.InPlaceUpdates
import io.bouckaert.kdav.storage.engine.file.ResourceFiles
import io.bouckaert.kdav.storage.engine.lock.BindingRecords
import io.bouckaert.kdav.storage.engine.lock.FileLockStore
import io.bouckaert.kdav.storage.engine.lock.InheritedLocks
import io.bouckaert.kdav.storage.engine.lock.LockRecords
import io.bouckaert.kdav.storage.engine.lock.RecordedLockTransfer
import io.bouckaert.kdav.storage.engine.lock.RecordedLocks
import io.bouckaert.kdav.storage.engine.operation.Coordinator
import io.bouckaert.kdav.storage.engine.operation.Session
import io.bouckaert.kdav.storage.engine.part.FileUpdates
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
import io.bouckaert.kdav.storage.engine.version.Histories
import io.bouckaert.kdav.storage.engine.version.SnapshotVersionStore
import io.bouckaert.kdav.storage.engine.version.SnapshotVersions
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.metadata.AttributeMetadataStore
import io.bouckaert.kdav.storage.metadata.MetadataStore

/**
 * What a store has for each [user], put together. This is the only place that knows which class does what: the parts
 * know each other by their interfaces.
 */
internal class UserParts(shared: SharedParts, fileSystem: FileSystem, user: String?) {
    private val files = ResourceFiles(shared.root, fileSystem)
    private val session = Session(shared.dispatcher, fileSystem)
    private val coordinator = Coordinator(files, shared.mutexes)
    private val metadata: MetadataStore = AttributeMetadataStore(fileSystem.attributes, fileSystem)

    private val lockRecords = LockRecords(files, metadata, shared.clock)
    private val bindingRecords = BindingRecords(files, metadata, coordinator)
    private val inheritedLocks = InheritedLocks(files, metadata, lockRecords, fileSystem)
    private val locks: ResourceLocks = RecordedLocks(files, metadata, lockRecords, inheritedLocks, user)
    private val lockTransfer: LockTransfer =
        RecordedLockTransfer(files, fileSystem, metadata, lockRecords, bindingRecords, inheritedLocks, locks)

    private val ordering: MemberOrdering = RecordedOrdering(files, fileSystem, metadata, locks)
    private val updates: FileUpdates = InPlaceUpdates(files, fileSystem, metadata)

    private val histories = Histories(files, fileSystem, metadata, shared.snapshots)
    private val fileVersions = SnapshotVersions(files, fileSystem, histories)
    private val snapshotSync = SnapshotSyncStore(session, files, fileSystem, metadata, shared.snapshots)

    private val describer: ResourceDescriber =
        FileDescriber(fileSystem, metadata, locks, shared.snapshots, snapshotSync, fileVersions)
    private val creator: ResourceCreator = HiddenResourceCreator(files, fileSystem, ordering)

    private val removal = Removal(files, fileSystem, locks, lockTransfer)
    private val renaming = Renaming(files, fileSystem, lockTransfer, removal)
    private val copier = TreeCopier(files, fileSystem, coordinator, metadata, ordering, removal)
    private val placement = CopyPlacement(
        files, fileSystem, coordinator, describer, locks, lockTransfer, ordering, updates, removal,
    )

    val reader: ResourceReader =
        FileResourceReader(session, files, fileSystem, coordinator, describer, locks, ordering, fileVersions)
    val content: ContentStore = FileContentStore(
        session, files, fileSystem, coordinator, describer, metadata, locks, ordering, updates,
    )
    val properties: PropertyStore =
        FilePropertyStore(session, fileSystem, coordinator, describer, metadata, locks, updates)
    val permissions: PermissionStore =
        FilePermissionStore(session, fileSystem.permissions, coordinator, describer, locks)
    val collections: CollectionStore = FileCollectionStore(
        session, files, fileSystem, coordinator, describer, creator, metadata, locks, ordering,
    )
    val redirects: RedirectStore = FileRedirectStore(session, files, coordinator, describer, creator, metadata, locks)
    val bindings: BindingStore = FileBindingStore(
        session, files, fileSystem, coordinator, describer, locks, lockTransfer, ordering, removal, renaming,
    )
    val copies: CopyStore =
        FileCopyStore(session, files, fileSystem, describer, ordering, fileVersions, removal, copier, placement)
    val moves: MoveStore = FileMoveStore(
        session, files, fileSystem, coordinator, describer, locks, lockTransfer, ordering, updates, removal, renaming,
    )
    val lockStore: LockStore = FileLockStore(
        session, files, fileSystem, coordinator, describer, creator, locks, lockRecords, bindingRecords,
        shared.clock, user,
    )
    val sync: SyncStore = snapshotSync
    val versions: VersionStore = SnapshotVersionStore(
        session, files, fileSystem, coordinator, describer, locks, updates, shared.snapshots, histories, fileVersions,
    )
}
