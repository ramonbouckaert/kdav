package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.destroySnapshots
import io.bouckaert.kdav.snapshotPrefix
import io.bouckaert.kdav.snapshotsFor
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.SYNC_TOKEN_PREFIX
import io.bouckaert.kdav.storage.engine.sync.SyncToken
import io.bouckaert.kdav.testRoot
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.zfs
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.inputStream
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SnapshotsTest {
    private val directory = createTestDirectory()
    private val root = ResourcePath(emptyList())
    private val dataset = Files.getFileStore(testRoot).name()

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
        destroySnapshots(directory)
    }

    private fun nameAt(age: Duration): String {
        val time = Instant.now().minus(age).truncatedTo(ChronoUnit.SECONDS).toString()
        return snapshotPrefix(directory) + time.replace(Regex("[-:]"), "").replace("Z", ".000000Z")
    }

    @Test
    fun `snapshots are kept for a week`() = runBlocking {
        val store = testStore(directory)
        val token = assertNotNull(store.changes(root, null, recurse = false)).token
        val current = snapshotsFor(directory).single()
        val old = nameAt(Duration.ofDays(7).plusMinutes(1))
        val recent = nameAt(Duration.ofDays(7).minusMinutes(1))
        val notOurs = "${snapshotPrefix(directory)}20200101"
        for (name in listOf(old, recent, notOurs)) zfs("snapshot", "$dataset@$name")
        store.removeExpired()
        assertEquals(listOf(recent, current, notOurs).sorted(), snapshotsFor(directory))
        assertEquals(emptyList(), store.changes(root, token, recurse = false)?.changes)
    }

    @Test
    fun `a snapshot that something else needs is left for later`() = runBlocking {
        val store = testStore(directory)
        val names = listOf(9L, 8L).map { nameAt(Duration.ofDays(it)) }
        for (name in names) zfs("snapshot", "$dataset@$name")
        zfs("hold", "test", "$dataset@${names.first()}")
        try {
            store.removeExpired()
            assertEquals(names.take(1), snapshotsFor(directory))
        } finally {
            zfs("release", "test", "$dataset@${names.first()}")
        }
        store.removeExpired()
        assertEquals(emptyList(), snapshotsFor(directory))
    }

    @Test
    fun `a file system without snapshots`() {
        val snapshots = Snapshots(snapshotPrefix(directory))
        assertEquals(dataset, snapshots.datasetOf(directory)?.name)
        assertEquals(testRoot, snapshots.datasetOf(directory)?.mountPoint)
        assertNull(snapshots.datasetOf(Path.of("/proc/self")))
        assertEquals(emptyList(), snapshotsFor(directory)) // it was only a trial
    }

    @Test
    fun `tokens survive being sent and returned`() {
        val names = listOf("a", "b c", "é", "100%", "a+b", "?&=;#", "<\">", "\n", "\uD83D\uDE00")
        val time = "20261225T103107.123456Z"
        for (progress in listOf(
            null,
            SyncToken.Progress(null, names),
            SyncToken.Progress("20261224T000000.000001Z", listOf("from=")),
        )) {
            val token = SyncToken(time, Long.MAX_VALUE shr 8, progress)
            val copy = assertNotNull(SyncToken.parse(token.toString()))
            assertEquals(token.toString(), copy.toString())
            assertTrue(URI(token.toString()).isAbsolute && token.toString().none { it in "<>&\"'" })
            assertEquals(time, copy.snapshot)
            assertEquals(token.collection, copy.collection)
            assertEquals(progress?.base, copy.progress?.base)
            assertEquals(progress?.last, copy.progress?.last)
        }
        for (text in listOf("", SYNC_TOKEN_PREFIX, "$SYNC_TOKEN_PREFIX$time", "$SYNC_TOKEN_PREFIX../../a/22")) {
            assertNull(SyncToken.parse(text), text)
        }
    }

    @Test
    fun `there is no snapshot of an impossible time`() {
        val snapshots = Snapshots(snapshotPrefix(directory))
        val dataset = assertNotNull(snapshots.datasetOf(directory))
        val made = snapshots.create(dataset)
        assertEquals(made.name.label, snapshots.find(dataset, made.name.time)?.name?.label)
        assertNull(snapshots.find(dataset, "20261332T000000.000000Z"))
        assertNull(snapshots.find(dataset, "20200101T000000.000000Z"))
    }

    /** Requests that waited for the same thing can ask at the same time. */
    @Test
    fun `snapshots that are made at the same time have different names`() {
        val now = Instant.now()
        val stores = List(2) { Snapshots(snapshotPrefix(directory)) { now } }
        val dataset = assertNotNull(stores.first().datasetOf(directory))
        val made = (stores + stores).map { it.create(dataset).name }
        assertEquals(made.map { it.label }, snapshotsFor(directory))
        assertEquals(4, made.distinctBy { it.made }.size)
    }

    @Test
    fun `what is in a snapshot has no snapshots`() {
        val snapshots = Snapshots(snapshotPrefix(directory))
        val made = snapshots.create(assertNotNull(snapshots.datasetOf(directory)))
        val old = made.path(directory)
        assertTrue(Files.isDirectory(old)) // this mounts it
        assertNull(snapshots.datasetOf(old))
    }

    @Test
    fun `a snapshot that is being read is left for later`() = runBlocking {
        directory.resolve("a").writeText("x")
        val store = testStore(directory)
        val name = nameAt(Duration.ofDays(8))
        zfs("snapshot", "$dataset@$name")
        testRoot.resolve(".zfs/snapshot/$name").resolve(testRoot.relativize(directory)).resolve("a").inputStream().use {
            assertEquals('x'.code, it.read())
            store.removeExpired()
            assertEquals(listOf(name), snapshotsFor(directory))
        }
        store.removeExpired()
        assertEquals(emptyList(), snapshotsFor(directory))
    }
}
