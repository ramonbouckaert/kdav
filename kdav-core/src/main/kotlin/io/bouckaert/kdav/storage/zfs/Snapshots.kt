package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.filesystem.Dataset
import io.bouckaert.kdav.storage.linux.Mount
import io.bouckaert.kdav.storage.metadata.snapshot.Snapshot
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotNames
import io.bouckaert.kdav.storage.metadata.snapshot.SnapshotStore
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicReference

/** Makes, finds and removes ZFS snapshots. The names of those that this makes start with [prefix]. */
internal class Snapshots(
    prefix: String = SnapshotNames.PREFIX,
    private val now: () -> Instant = Instant::now,
) : SnapshotStore {
    private val names = SnapshotNames(prefix)
    private val trials = Trials(::problemWith)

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
        val snapshot = create(dataset)
        val isVisible = exists(snapshot)
        destroy(snapshot)
        if (isVisible) null else "${dataset.snapshots} does not show snapshots"
    } catch (e: IOException) {
        if (e.isBusy) null else e.message // it is allowed, and will be destroyed when it expires
    }

    /** Only the list is right: once looked at, the directory of a destroyed snapshot stays, and is empty. */
    override fun exists(snapshot: Snapshot): Boolean = try {
        ZfsListing.all(snapshot.dataset.snapshots).any { it.fileName.toString() == snapshot.name.label }
    } catch (_: FileSystemException) {
        false
    }

    override fun create(dataset: Dataset): Snapshot =
        Snapshot(dataset, names.at(nextTime())).also { zfs("snapshot", it.fullName) }

    /**
     * The present time, or a little later if that is taken. Requests that waited for the same list of snapshots go on
     * at the same time, and then their snapshots would get the same name.
     */
    private fun nextTime(): Instant =
        lastTime.updateAndGet { maxOf(now().truncatedTo(ChronoUnit.MICROS), it.plus(1, ChronoUnit.MICROS)) }

    /** What ZFS calls it. */
    private val Snapshot.fullName: String get() = "${dataset.name}@${name.label}"

    override fun find(dataset: Dataset, time: String): Snapshot? =
        names.at(time)?.let { Snapshot(dataset, it) }?.takeIf { exists(it) }

    override fun latest(dataset: Dataset): Snapshot? = all(dataset).maxByOrNull { it.name.time }

    /** All that kdav made. */
    private fun all(dataset: Dataset): List<Snapshot> =
        ZfsListing.all(dataset.snapshots)
            .mapNotNull { path -> names.parse(path.fileName.toString())?.let { Snapshot(dataset, it) } }

    override fun destroyExpired(directory: Path) {
        val all = Mount.all()
        val mounts = all.filter { it.point.startsWith(directory) } + mountOf(directory, all)
        val end = Instant.now() - LIFETIME
        val datasets = mounts.mapNotNull { datasetAt(it) }.distinctBy { it.name }
        for (dataset in datasets.filter { Files.isDirectory(it.snapshots) }) {
            for (snapshot in all(dataset).filter { it.name.made < end }) {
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

    /** Finds out whether this process can use snapshots of a dataset, because no command says what a user may do. */
    private class Trials(
        /** Tries it, and returns what the problem is, or null if there is none. */
        private val attempt: (Dataset) -> String?,
    ) {
        private class Trial(val succeeded: Boolean, val time: Long)

        /** By the name of the dataset. */
        private val trials = HashMap<String, Trial>()

        /** Finds out once. Failures are tried again after a while. */
        fun isUsable(dataset: Dataset): Boolean = synchronized(trials) {
            val previous = trials[dataset.name]
            if (previous != null && (previous.succeeded || System.nanoTime() - previous.time < RETRY_AFTER.toNanos())) {
                return previous.succeeded
            }
            val problem = attempt(dataset)
            if (problem != null && previous == null) logger.warn("No sync on {}: {}", dataset.name, problem)
            trials[dataset.name] = Trial(problem == null, System.nanoTime())
            return problem == null
        }

        private companion object {
            val RETRY_AFTER: Duration = Duration.ofMinutes(1)
        }
    }

    private companion object {
        /** How long a client can go without a sync before it has to start from the beginning. */
        val LIFETIME: Duration = Duration.ofDays(7)
        const val ATTEMPTS = 10

        /** That of the last snapshot, in whichever store. Names have only microseconds. */
        val lastTime = AtomicReference(Instant.EPOCH)

        val logger = LoggerFactory.getLogger(Snapshots::class.java)!!
    }
}
