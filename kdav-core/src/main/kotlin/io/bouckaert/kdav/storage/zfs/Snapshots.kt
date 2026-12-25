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

/**
 * Makes, finds and removes ZFS snapshots. The names of those for sync tokens are [prefix], `sync-` and the time. The
 * names of those for versions are [prefix], `version-`, the time and the inode number of the file. If that version was
 * an earlier one again, its hash comes last.
 */
internal class Snapshots(
    private val prefix: String = "kdav-",
    /** Whether files can have versions in snapshots that something else made. */
    private val includesOthers: Boolean = true,
) {
    private val syncPrefix = "${prefix}sync-"
    private val versionName = Regex("${Regex.escape(prefix)}version-($TIME)-(([0-9a-f]+)(?:-[0-9a-f]{32})?)")

    /** A dataset whose top directory is at [mountPoint]. */
    class Dataset(val name: String, val mountPoint: Path) {
        /** ZFS shows every snapshot in here. */
        val snapshots: Path = mountPoint.resolve(SNAPSHOT_DIRECTORY).resolve("snapshot")
    }

    inner class Snapshot(val dataset: Dataset, val label: String) {
        val name: String get() = "${dataset.name}@$label"
        private val root: Path get() = dataset.snapshots.resolve(label)
        private val version = versionName.matchEntire(label)?.groupValues

        /** The time in the name, if kdav made this. */
        val time: String = version?.get(1) ?: label.removePrefix(syncPrefix)

        /** The inode number of the only file that this has a version of, or null if it can have one of any file. */
        val inode: Long? = version?.get(3)?.toLongOrNull(16)

        /** The earlier version that the file had been changed back to, if this was made because of that. */
        val restored: VersionId? = version?.get(2)?.let { VersionId.parse(it) }

        /** When kdav made this, or null if something else did. */
        val made: Instant?
            get() = try {
                timeFormat.parse(time, Instant::from)
            } catch (_: DateTimeParseException) {
                null
            }

        /** Only the list is right: once looked at, the directory of a destroyed snapshot stays, and is empty. */
        fun exists(): Boolean = try {
            Files.newDirectoryStream(dataset.snapshots) { it.fileName.toString() == label }.use { it.any() }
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
        if (problem != null && previous == null) logger.warn("No sync or versions on {}: {}", dataset.name, problem)
        trials[dataset.name] = Trial(problem == null, System.nanoTime())
        return problem == null
    }

    /** Makes a snapshot for a sync token. */
    fun create(dataset: Dataset): Snapshot = create(dataset, syncPrefix + now())

    /** Makes a snapshot for a version of the file with this [inode]. It can be an earlier version, [restored]. */
    fun createVersion(dataset: Dataset, inode: Long, restored: VersionId? = null): Snapshot =
        create(dataset, "${prefix}version-${now()}-${restored ?: inode.toString(16)}")

    private fun create(dataset: Dataset, label: String): Snapshot =
        Snapshot(dataset, label).also { zfs("snapshot", it.name) }

    private fun now() = timeFormat.format(Instant.now())

    /** The snapshot for a sync token that was made at this [time], or null if it is gone. */
    fun find(dataset: Dataset, time: String): Snapshot? =
        Snapshot(dataset, syncPrefix + time).takeIf { it.exists() }

    /** The newest snapshot for a sync token. */
    fun latest(dataset: Dataset): Snapshot? = forSync(dataset).maxByOrNull { it.time }

    private fun forSync(dataset: Dataset): List<Snapshot> = all(dataset, "$syncPrefix*").filter { it.made != null }

    /** The snapshots that can have a version of the file with this [inode]. */
    fun withVersionsOf(dataset: Dataset, inode: Long): List<Snapshot> =
        all(dataset, if (includesOthers) "*" else "$prefix*")
            .filter { !it.label.startsWith(syncPrefix) && (it.inode == null || it.inode == inode) }

    private fun all(dataset: Dataset, pattern: String): List<Snapshot> =
        Files.newDirectoryStream(dataset.snapshots, pattern).use { found ->
            found.map { Snapshot(dataset, it.fileName.toString()) }
        }

    /** Destroys the snapshots of the datasets in [directory], and of the one that it is on, that are too old. */
    fun destroyExpired(directory: Path) {
        val all = Mount.all()
        val mounts = all.filter { it.point.startsWith(directory) } + mountOf(directory, all)
        val end = Instant.now() - LIFETIME
        val datasets = mounts.mapNotNull { datasetAt(it) }.distinctBy { it.name }
        for (dataset in datasets.filter { Files.isDirectory(it.snapshots) }) {
            for (snapshot in forSync(dataset).filter { checkNotNull(it.made) < end }) {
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
        const val TIME = """\d{8}T\d{6}\.\d{6}Z"""

        val logger = LoggerFactory.getLogger(Snapshots::class.java)!!
        val timeFormat = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss.SSSSSS'Z'").withZone(ZoneOffset.UTC)!!

        /** Many systems leave the directory that it is in out of the `PATH` of ordinary users. */
        val command: String by lazy {
            (System.getenv("PATH").orEmpty().split(':') + listOf("/usr/local/sbin", "/usr/sbin", "/sbin"))
                .map { File(it, "zfs") }.firstOrNull { it.canExecute() }?.path ?: "zfs"
        }
    }
}
