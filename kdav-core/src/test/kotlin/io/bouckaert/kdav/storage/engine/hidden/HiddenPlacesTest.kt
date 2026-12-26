package io.bouckaert.kdav.storage.engine.hidden

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.snapshotPrefix
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.engine.SharedParts
import io.bouckaert.kdav.storage.engine.StorageEngine
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.storage.zfs.Snapshots
import io.bouckaert.kdav.storage.zfs.StoredNames
import io.bouckaert.kdav.storage.zfs.ZfsFileSystem
import io.bouckaert.kdav.testStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What is not finished yet is hidden, next to where it will be. It must not stay there if something goes wrong. */
class HiddenPlacesTest {
    private val directory = createTestDirectory()
    private var now = Instant.now()
    private val store = testStore(directory, clock = { now })
    private val collection = directory.resolve("c").createDirectory()

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun path(name: String) = ResourcePath(name.split('/'))

    /** What is hidden anywhere in the directory. */
    private fun hidden(): List<String> = directory.toFile().walk().filter { it.name.startsWith(".kdav-") }
        .map { it.relativeTo(directory.toFile()).path }.sorted().toList()

    private suspend fun reason(block: suspend () -> Unit) = assertFailsWith<StoreException> { block() }.reason

    private suspend fun put(name: String, during: suspend () -> Unit) =
        store.put(path(name), Upload {
            it.write(ByteBuffer.wrap("x".toByteArray()))
            assertEquals(1, hidden().size)
            during()
        }) {}

    @Test
    fun `an upload leaves nothing behind if the collection is moved`() = runBlocking {
        assertEquals(Reason.NotFound, reason { put("c/a") { collection.moveTo(directory.resolve("d")) } })
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `a copy leaves nothing behind if the collection is moved`() = runBlocking {
        directory.resolve("source/s").createDirectories().resolve("a").writeText("x")
        var checks = 0
        val reason = reason {
            store.copy(path("source"), path("c/copy"), recurse = true) { _, _ ->
                // It is checked for the second time when the copy is complete.
                if (++checks == 2) collection.moveTo(directory.resolve("d"))
            }
        }
        assertEquals(Reason.NotFound, reason)
        assertEquals(emptyList(), hidden())
    }

    /** An upload to a collection that nobody may change any more when it is complete. */
    private suspend fun leaveSomething() {
        store.removeExpired()
        assertEquals(Reason.NotPermitted, reason { put("c/a") { collection.toFile().setWritable(false) } })
        store.removeExpired()
        assertEquals(1, hidden().size)
        collection.toFile().setWritable(true)
    }

    @Test
    fun `what cannot be deleted at the time is deleted later`() = runBlocking {
        leaveSomething()
        store.removeExpired()
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `what cannot be deleted at the time is found after a day if the collection is moved`() = runBlocking {
        leaveSomething()
        collection.moveTo(directory.resolve("d"))
        store.removeExpired()
        assertEquals(1, hidden().size)
        now += Duration.ofHours(25)
        store.removeExpired()
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `what an earlier process left behind is deleted as soon as that is possible`() = runBlocking {
        collection.resolve(".kdav-upload-1").createDirectory()
        collection.toFile().setWritable(false)
        now += Duration.ofHours(25)
        store.removeExpired()
        assertEquals(1, hidden().size)
        collection.toFile().setWritable(true)
        store.removeExpired()
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `what an earlier process left behind is deleted after a day`() = runBlocking {
        val precious = directory.resolve("precious").createDirectory().resolve("a").apply { writeText("x") }
        collection.resolve(".kdav-upload-1/d/e").createDirectories().resolve("a").writeText("x")
        Files.createSymbolicLink(collection.resolve(".kdav-upload-1/d/link"), precious.parent)
        directory.resolve(".kdav-upload-2").writeText("x")
        // This could be the only copy of something.
        collection.resolve(".kdav-replaced-3").createDirectory().resolve("a").writeText("x")
        directory.resolve(".kdav-other/.kdav-upload-4").createDirectories()
        directory.resolve("kdav-upload-5").writeText("x")

        val before = hidden()
        store.removeExpired()
        now += Duration.ofHours(23)
        store.removeExpired()
        assertEquals(before, hidden())
        now += Duration.ofHours(2)
        store.removeExpired()
        assertEquals(listOf(".kdav-other", ".kdav-other/.kdav-upload-4", "c/.kdav-replaced-3"), hidden())
        assertTrue(precious.exists() && directory.resolve("kdav-upload-5").exists())
    }

    @Test
    fun `something is not left behind while it still changes`() = runBlocking {
        val place = collection.resolve(".kdav-upload-1")
        val inside = place.resolve("d").createDirectories()
        val created = (Files.getAttribute(place, "unix:ctime") as FileTime).toInstant()
        Thread.sleep(100)
        inside.resolve("a").writeText("x")
        now = created + Duration.ofDays(1) + Duration.ofMillis(50)
        store.removeExpired()
        assertTrue(inside.resolve("a").exists())
        now += Duration.ofDays(1)
        store.removeExpired()
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `an upload can take as long as it likes`() = runBlocking<Unit> {
        put("c/a") {
            now += Duration.ofDays(2)
            store.removeExpired()
            testStore(directory).removeExpired() // as another process would, to which this upload is new
            assertEquals(1, hidden().size)
        }
        assertEquals("x", collection.resolve("a").readText())
        assertEquals(emptyList(), hidden())
    }

    /** A store that runs [onStep] whenever it is about to access files, with the number of times that it has. */
    private fun storeInSteps(onStep: (Int) -> Unit): ResourceStore {
        val steps = AtomicInteger()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                onStep(steps.incrementAndGet())
                Dispatchers.IO.dispatch(context, block)
            }
        }
        return testStore(directory, dispatcher = dispatcher, clock = { now })
    }

    @Test
    fun `a search for what was left behind can be stopped`() = runBlocking {
        repeat(20) { directory.resolve("$it/.kdav-upload-$it").createDirectories() }
        lateinit var search: Job
        val store = storeInSteps { if (it == 10) search.cancel() }
        now += Duration.ofDays(2)
        search = launch(start = CoroutineStart.LAZY) { store.removeExpired() }
        search.join()
        assertTrue(hidden().size in 1..19, "${hidden()}")
        now += Duration.ofDays(2)
        store.removeExpired()
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `there is no search if nothing can have been left behind`() = runBlocking {
        val collections = 20
        repeat(collections) { directory.resolve("$it").createDirectory() }
        var steps = 0
        val store = storeInSteps { steps++ }
        store.removeExpired()
        assertTrue(steps > collections)
        repeat(10) {
            now += Duration.ofDays(1)
            steps = 0
            store.removeExpired()
            assertTrue(steps < collections)
        }
    }

    /** Moves the collection `new` over `c/old`, and runs [before] and [after] around the rename that does this. */
    private suspend fun replace(before: () -> Unit = {}, after: () -> Unit = {}) {
        for (name in listOf("new", "c/old")) directory.resolve(name).createDirectory().resolve("a").writeText(name)
        val real = ZfsFileSystem(user = null, StoredNames())
        val fileSystem = object : FileSystem by real {
            override fun move(source: Path, target: Path) {
                before()
                real.move(source, target)
                after()
            }
        }
        val snapshots = Snapshots(snapshotPrefix(directory))
        val store = StorageEngine(SharedParts(directory.toRealPath(), snapshots, Dispatchers.IO) { now }, fileSystem)
        store.move(path("new"), path("c/old")) { _, _ -> }
    }

    @Test
    fun `a collection comes back if what is to replace it cannot get there`() = runBlocking {
        assertEquals(Reason.NotFound, reason { replace(before = { collection.moveTo(directory.resolve("d")) }) })
        assertEquals("c/old", directory.resolve("d/old/a").readText())
        assertEquals("new", directory.resolve("new/a").readText())
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `nothing is left of a replaced collection if the one above it is moved`() = runBlocking {
        assertEquals(Reason.NotFound, reason { replace(after = { collection.moveTo(directory.resolve("d")) }) })
        assertEquals("new", directory.resolve("d/old/a").readText())
        assertEquals(emptyList(), hidden())
    }

    @Test
    fun `what the user may not delete in a replaced collection is not lost`() = runBlocking {
        // It was not there yet when kdav checked what the user may delete.
        lateinit var theirs: Path
        replace(after = {
            val replaced = collection.listDirectoryEntries(".kdav-*").single()
            theirs = replaced.resolve("theirs").createDirectory()
            theirs.resolve("a").writeText("x")
            theirs.toFile().setWritable(false)
        })
        theirs.toFile().setWritable(true)
        assertEquals("new", collection.resolve("old/a").readText())
        assertEquals(listOf("theirs"), theirs.parent.listDirectoryEntries().map { it.name })
        now += Duration.ofDays(365)
        store.removeExpired()
        assertEquals("x", theirs.resolve("a").readText())
    }

    @Test
    fun `nothing is left behind in a collection that cannot be listed`() = runBlocking {
        collection.toFile().setReadable(false)
        assertFailsWith<IllegalStateException> {
            store.put(path("c/a"), Upload { error("connection lost") }) {}
        }
        store.put(path("c/b"), Upload {}) {}
        collection.toFile().setReadable(true)
        assertEquals(listOf("b"), collection.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a symlink with a hidden name is not kdav's`() = runBlocking {
        val link = Files.createSymbolicLink(collection.resolve(".kdav-upload-1"), directory)
        now += Duration.ofDays(2)
        store.removeExpired()
        assertTrue(Files.isSymbolicLink(link))
        link.toFile().delete()
        Unit
    }
}
