package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.Dataset
import io.bouckaert.kdav.storage.linux.Mount
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotName
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotNames
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import io.bouckaert.kdav.storage.metadata.snapshot.VersionId
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/** Makes, finds and removes ZFS snapshots. The names of those that this makes start with [prefix]. */
internal class Snapshots(
    prefix: String = "kdav-",
    /** Whether files can have versions in snapshots that something else made. */
    private val includesOthers: Boolean = true,
) : SnapshotStore {
    private val names = SnapshotNames(prefix)
    private val trials = SnapshotTrials(::problemWith)

    override fun datasetOf(directory: Path): Dataset? =
        datasetAt(mountOf(directory, Mount.all()))?.takeIf { trials.isUsable(it) }

    private fun mountOf(directory: Path, mounts: List<Mount>): Mount =
        mounts.filter { directory.startsWith(it.point) }.asReversed().maxBy { it.point.nameCount }

    /** Null if something else is mounted there, such as a snapshot, or only a part of a dataset. */
    private fun datasetAt(mount: Mount): Dataset? =
        if (mount.type == "zfs" && mount.root == "/" && '@' !in mount.source) Dataset(mount.source, mount.point)
        else null

    /** Why this process cannot use snapshots of [dataset], or null if it can. */
    private fun problemWith(dataset: Dataset): String? = try {
        val snapshot = createForSync(dataset)
        val isVisible = exists(snapshot)
        destroy(snapshot)
        if (isVisible) null else "${dataset.snapshots} does not show snapshots"
    } catch (e: IOException) {
        if (e.isBusy) null else e.message // it is allowed, and will be destroyed when it expires
    }

    /** Only the list is right: once looked at, the directory of a destroyed snapshot stays, and is empty. */
    override fun exists(snapshot: Snapshot): Boolean = try {
        Files.newDirectoryStream(snapshot.dataset.snapshots) { it.fileName.toString() == snapshot.name.label }
            .use { it.any() }
    } catch (_: FileSystemException) {
        false
    }

    override fun createForSync(dataset: Dataset): Snapshot = create(dataset, names.forSync())

    override fun createForVersion(dataset: Dataset, inode: Long, restored: VersionId?): Snapshot =
        create(dataset, names.forVersion(inode, restored))

    private fun create(dataset: Dataset, name: SnapshotName): Snapshot =
        Snapshot(dataset, name).also { zfs("snapshot", it.fullName) }

    /** What ZFS calls it. */
    private val Snapshot.fullName: String get() = "${dataset.name}@${name.label}"

    override fun findForSync(dataset: Dataset, time: String): Snapshot? =
        Snapshot(dataset, names.forSync(time)).takeIf { exists(it) }

    override fun latestForSync(dataset: Dataset): Snapshot? = forSync(dataset).maxByOrNull { it.name.time }

    private fun forSync(dataset: Dataset): List<Snapshot> =
        all(dataset, names.syncPattern).filter { it.name.made != null }

    override fun withVersionsOf(dataset: Dataset, inode: Long): List<Snapshot> =
        all(dataset, if (includesOthers) "*" else names.pattern)
            .filter { !it.name.isForSync && (it.name.inode == null || it.name.inode == inode) }

    private fun all(dataset: Dataset, pattern: String): List<Snapshot> =
        Files.newDirectoryStream(dataset.snapshots, pattern).use { found ->
            found.map { Snapshot(dataset, names.parse(it.fileName.toString())) }
        }

    override fun destroyExpired(directory: Path) {
        val all = Mount.all()
        val mounts = all.filter { it.point.startsWith(directory) } + mountOf(directory, all)
        val end = Instant.now() - LIFETIME
        val datasets = mounts.mapNotNull { datasetAt(it) }.distinctBy { it.name }
        for (dataset in datasets.filter { Files.isDirectory(it.snapshots) }) {
            for (snapshot in forSync(dataset).filter { checkNotNull(it.name.made) < end }) {
                try {
                    destroy(snapshot)
                } catch (e: IOException) {
                    logger.warn("Could not destroy a snapshot that is no longer needed: {}", e.message)
                }
            }
        }
    }

    /** A snapshot is sometimes in use for a moment after something in it was first looked at. */
    private fun destroy(snapshot: Snapshot) {
        repeat(ATTEMPTS - 1) {
            try {
                zfs("destroy", snapshot.fullName)
                return
            } catch (e: IOException) {
                if (!e.isBusy) throw e
                Thread.sleep(50)
            }
        }
        zfs("destroy", snapshot.fullName)
    }

    private val IOException.isBusy: Boolean get() = message.orEmpty().endsWith("dataset is busy")

    private companion object {
        /** How long a client can go without a sync before it has to start from the beginning. */
        val LIFETIME: Duration = Duration.ofDays(7)
        const val ATTEMPTS = 10

        val logger = LoggerFactory.getLogger(Snapshots::class.java)!!
    }
}
