package io.bouckaert.kdav.storage.engine.collection

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.storage.Placement
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.testStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CUSTOM = "DAV:custom"

/** How the order of a collection's members (RFC 3648) is kept on ZFS. */
class RecordedOrderingTest {
    private val root = createTestDirectory()
    private val store = testStore(root)
    private val collection = path("c")
    private val directory = root.resolve("c")

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    private fun path(path: String) = ResourcePath(path.split('/'))

    private suspend fun create(vararg names: String) {
        store.createCollection(collection, orderingType = CUSTOM)
        for (name in names) put(name)
    }

    private suspend fun put(name: String, position: Position? = null) =
        store.put(collection / name, Upload { it.write(ByteBuffer.wrap("x".toByteArray())) }, position = position) {}

    private suspend fun names(path: String = "c") = store.members(path(path)).map { it.name }

    private suspend fun move(vararg placements: Placement) = store.reorder(collection, placements.toList()) { CUSTOM }

    private fun attribute(path: Path = directory) = String(Files.getAttribute(path, "user:kdav.order") as ByteArray)

    private fun setAttribute(value: String) =
        Files.setAttribute(directory, "user:kdav.order", ByteBuffer.wrap(value.toByteArray()))

    /** Creates files as another program would, with a different creation time for each. */
    private fun createOutside(vararg names: String) {
        for (name in names) {
            directory.resolve(name).writeText("x")
            Thread.sleep(20) // longer than a tick of the clock that ZFS uses
        }
    }

    @Test
    fun `what another program adds comes last, oldest first`() = runBlocking<Unit> {
        create("b", "a")
        createOutside("z", "y", "x")
        assertEquals(listOf("b", "a", "z", "y", "x"), names())
        put("c")
        assertEquals(listOf("b", "a", "z", "y", "x", "c"), names())
        // They have a place of their own now, and keep it if the program saves them by replacing them.
        Files.delete(directory.resolve("z"))
        createOutside("z")
        assertEquals(listOf("b", "a", "z", "y", "x", "c"), names())
    }

    @Test
    fun `a member that another program removes leaves no gap`() = runBlocking<Unit> {
        create("a", "b", "c")
        Files.delete(directory.resolve("b"))
        assertEquals(listOf("a", "c"), names())
        assertEquals(Reason.PositionNotFound, assertFailsWith<StoreException> { put("d", Position.After("b")) }.reason)
        put("d", Position.After("a"))
        assertEquals(listOf("a", "d", "c"), names())
        assertEquals("$CUSTOM\na\nd\nc", attribute())
    }

    @Test
    fun `the order can be set by hand`() = runBlocking<Unit> {
        directory.createDirectory()
        for (name in listOf("a", "b", "c")) directory.resolve(name).writeText("x")
        setAttribute("urn:mine\nc\na\nb\nc\n")
        assertEquals("urn:mine", store.find(collection)!!.orderingType)
        assertEquals(listOf("c", "a", "b"), names())
        setAttribute("nonsense")
        assertNull(store.find(collection)!!.orderingType)
        assertEquals(listOf("a", "b", "c"), names())
    }

    @Test
    fun `symlinks and hidden files have no place`() = runBlocking<Unit> {
        create("a")
        Files.createSymbolicLink(directory.resolve("link"), directory.resolve("a"))
        directory.resolve(".kdav-upload-x").writeText("x")
        for (name in listOf("link", ".kdav-upload-x")) {
            val error = assertFailsWith<StoreException> { put("b", Position.Before(name)) }
            assertEquals(Reason.PositionNotFound, error.reason, name)
        }
        put("b")
        assertEquals("$CUSTOM\na\nb", attribute())
    }

    @Test
    fun `the order is put back if a member cannot be added`() = runBlocking<Unit> {
        create("b", "a")
        Files.createSymbolicLink(directory.resolve("link"), directory.resolve("a"))
        val before = attribute()
        assertEquals(Reason.NameNotAllowed, assertFailsWith<StoreException> { put("link", Position.First) }.reason)
        assertEquals(before, attribute())
        assertTrue(directory.listDirectoryEntries(".kdav-*").isEmpty())
    }

    @Test
    fun `the order is put back if a copy fails part way`() = runBlocking<Unit> {
        create("z")
        for (name in listOf("s", "c/t")) {
            store.createCollection(path(name))
            root.resolve(name).resolve("f").writeText(name)
        }
        put("y")
        val before = attribute()
        root.resolve("c/t/f").toFile().setWritable(false) // so it cannot be overwritten
        val result = store.copy(path("s"), path("c/t"), true, position = Position.First) { _, _ -> }
        assertEquals(listOf(path("c/t/f")), result.failures.map { it.path })
        assertEquals(before, attribute())
        assertEquals(listOf("z", "t", "y"), names())
    }

    @Test
    fun `a copy of an ordered collection has the same order`() = runBlocking<Unit> {
        create("b", "c", "a")
        store.copy(collection, path("d"), true) { _, _ -> }
        assertEquals(listOf("b", "c", "a"), names("d"))
        assertEquals(CUSTOM, store.find(path("d"))!!.orderingType)
        // Over a collection with an order of its own, which is replaced like everything else.
        store.createCollection(path("e"), orderingType = "urn:e")
        for (name in listOf("a", "x", "b")) root.resolve("e/$name").writeText("x")
        store.copy(collection, path("e"), true) { _, _ -> }
        assertEquals(listOf("b", "c", "a"), names("e"))
        assertEquals(CUSTOM, store.find(path("e"))!!.orderingType)
    }

    @Test
    fun `a member that is renamed keeps its place, or takes that of what it replaces`() = runBlocking<Unit> {
        create("c", "a", "b")
        store.createCollection(path("c/d"))
        store.move(path("c/a"), path("c/z")) { _, _ -> }
        assertEquals(listOf("c", "z", "b", "d"), names())
        store.move(path("c/d"), path("c/a")) { _, _ -> }
        assertEquals(listOf("c", "z", "b", "a"), names())
        store.move(path("c/c"), path("c/b")) { _, _ -> }
        assertEquals(listOf("z", "b", "a"), names())
    }

    @Test
    fun `a file that has two paths in a collection has two places`() = runBlocking<Unit> {
        create("b", "a")
        store.bind(path("c/b"), path("c/z"), position = Position.First) { _, _ -> }
        assertEquals(listOf("z", "b", "a"), names())
        assertEquals(false, store.bind(path("c/b"), path("c/z"), position = Position.Last) { _, _ -> })
        assertEquals(listOf("b", "a", "z"), names())
        store.move(path("c/b"), path("c/z")) { _, _ -> } // the same file already
        assertEquals(listOf("a", "z"), names())
    }

    @Test
    fun `more members than fit can still be added at the end`() = runBlocking<Unit> {
        val names = (100..199).map { "$it-" + "x".repeat(200) } // 20K, and there is room for 16K
        create(*names.toTypedArray())
        assertEquals(names, names())
        put("first", Position.First)
        assertEquals(listOf("first") + names, names())
        // Something in the middle would need all of the names before it to be recorded.
        val last = Position.Before(names.last())
        assertEquals(Reason.InsufficientStorage, assertFailsWith<StoreException> { put("new", last) }.reason)
        assertTrue(!directory.resolve("new").exists())
        val failure = move(Placement(names.last(), Position.Before(names[98]))).single()
        assertEquals(collection / names.last(), failure.path)
        assertEquals(Reason.InsufficientStorage, failure.cause.reason)
        assertEquals(listOf("first") + names, names())
    }

    @Test
    fun `members added at the same time all get a place`() = runBlocking<Unit> {
        create()
        val names = (1..8).flatMap { i -> (1..10).map { "$i-$it" } }
        names.groupBy { it.first() }.values.map { group ->
            async(Dispatchers.IO) {
                put(group.first(), Position.First)
                for ((previous, name) in group.zipWithNext()) put(name, Position.After(previous))
            }
        }.awaitAll()
        val result = names()
        assertEquals(names.toSet(), result.toSet())
        assertEquals(names.size, result.size)
        assertEquals(listOf(CUSTOM) + result, attribute().lines())
        for (group in names.groupBy { it.first() }.values) assertEquals(group, result.filter { it in group })
    }
}
