package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.SystemUser
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Makes and removes the ZFS snapshots that sync tokens stand for. Their names are [prefix] and the time. */
internal class Snapshots(private val prefix: String = "kdav-sync-") {
    /** A dataset whose top directory is at [mountPoint]. */
    class Dataset(val name: String, val mountPoint: Path) {
        /** ZFS shows every snapshot in here. */
        val snapshots: Path = mountPoint.resolve(SNAPSHOT_DIRECTORY).resolve("snapshot")
    }

    inner class Snapshot(val dataset: Dataset, val time: String) {
        val name: String get() = "${dataset.name}@$prefix$time"
        private val root: Path get() = dataset.snapshots.resolve(prefix + time)

        /** Only the list is right: once looked at, the directory of a destroyed snapshot stays, and is empty. */
        fun exists(): Boolean = try {
            Files.newDirectoryStream(dataset.snapshots) { it.fileName == root.fileName }.use { it.any() }
        } catch (_: FileSystemException) {
            false
        }

        /** Where to find what was at the path [current] in the dataset. */
        fun path(current: Path): Path = root.resolve(dataset.mountPoint.relativize(current))
    }

    private class Trial(val succeeded: Boolean, val time: Long)

    /** By dataset, whether this process can use snapshots of it. */
    private val trials = HashMap<String, Trial>()

    /** The dataset that has [directory], or null if there cannot be snapshots of it. */
    fun datasetOf(directory: Path): Dataset? {
        return datasetAt(mountOf(directory, Mount.all()))?.takeIf { isUsable(it) }
    }

    private fun mountOf(directory: Path, mounts: List<Mount>): Mount =
        mounts.filter { directory.startsWith(it.point) }.asReversed().maxBy { it.point.nameCount }

    /** Null if something else is mounted there, such as a snapshot, or only a part of a dataset. */
    private fun datasetAt(mount: Mount): Dataset? =
        if (mount.type == "zfs" && mount.root == "/" && '@' !in mount.source) Dataset(mount.source, mount.point)
        else null

    /** Finds out once, because no command says what a user may do. Failures are tried again after a while. */
    private fun isUsable(dataset: Dataset): Boolean = synchronized(trials) {
        val previous = trials[dataset.name]
        if (previous != null && (previous.succeeded || System.nanoTime() - previous.time < RETRY_AFTER.toNanos())) {
            return previous.succeeded
        }
        val problem = try {
            val snapshot = create(dataset)
            val isVisible = snapshot.exists()
            destroy(snapshot)
            if (isVisible) null else "${dataset.snapshots} does not show snapshots"
        } catch (e: IOException) {
            if (e.isBusy) null else e.message // it is allowed, and will be destroyed when it expires
        }
        if (problem != null && previous == null) logger.warn("No sync-collection on {}: {}", dataset.name, problem)
        trials[dataset.name] = Trial(problem == null, System.nanoTime())
        return problem == null
    }

    fun create(dataset: Dataset): Snapshot =
        Snapshot(dataset, timeFormat.format(Instant.now())).also { zfs("snapshot", it.name) }

    /** The snapshot with this [time], or null if it is gone. */
    fun find(dataset: Dataset, time: String): Snapshot? = Snapshot(dataset, time).takeIf { it.exists() }

    fun latest(dataset: Dataset): Snapshot? = all(dataset).maxByOrNull { it.time }

    private fun all(dataset: Dataset): List<Snapshot> =
        Files.newDirectoryStream(dataset.snapshots, "$prefix*").use { found ->
            found.map { Snapshot(dataset, it.fileName.toString().removePrefix(prefix)) }.filter { timeOf(it) != null }
        }

    /** Null if something else made this snapshot. */
    private fun timeOf(snapshot: Snapshot): Instant? = try {
        timeFormat.parse(snapshot.time, Instant::from)
    } catch (_: DateTimeParseException) {
        null
    }

    /** Destroys the snapshots of the datasets in [directory], and of the one that it is on, that are too old. */
    fun destroyExpired(directory: Path) {
        val all = Mount.all()
        val mounts = all.filter { it.point.startsWith(directory) } + mountOf(directory, all)
        val end = Instant.now() - LIFETIME
        val datasets = mounts.mapNotNull { datasetAt(it) }.distinctBy { it.name }
        for (dataset in datasets.filter { Files.isDirectory(it.snapshots) }) {
            for (snapshot in all(dataset).filter { checkNotNull(timeOf(it)) < end }) {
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
                return zfs("destroy", snapshot.name)
            } catch (e: IOException) {
                if (!e.isBusy) throw e
                Thread.sleep(50)
            }
        }
        zfs("destroy", snapshot.name)
    }

    private val IOException.isBusy: Boolean get() = message.orEmpty().endsWith("dataset is busy")

    /** Runs a command as this process, for whoever the current thread is acting. */
    private fun zfs(vararg arguments: String) = ThreadUser.run(SystemUser.process) {
        val builder = ProcessBuilder(command, *arguments).redirectErrorStream(true)
        builder.environment()["LC_ALL"] = "C"
        val process = builder.start()
        process.outputStream.close()
        val output = process.inputReader().use { it.readText() }
        if (process.waitFor() != 0) throw IOException(output.lines().filter { it.isNotBlank() }.joinToString(" "))
    }

    private companion object {
        /** How long a client can go without a sync before it has to start from the beginning. */
        val LIFETIME: Duration = Duration.ofDays(7)
        val RETRY_AFTER: Duration = Duration.ofMinutes(1)
        const val ATTEMPTS = 10

        val logger = LoggerFactory.getLogger(Snapshots::class.java)!!
        val timeFormat = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss.SSSSSS'Z'").withZone(ZoneOffset.UTC)!!

        /** Many systems leave the directory that it is in out of the `PATH` of ordinary users. */
        val command: String by lazy {
            (System.getenv("PATH").orEmpty().split(':') + listOf("/usr/local/sbin", "/usr/sbin", "/sbin"))
                .map { File(it, "zfs") }.firstOrNull { it.canExecute() }?.path ?: "zfs"
        }
    }
}
