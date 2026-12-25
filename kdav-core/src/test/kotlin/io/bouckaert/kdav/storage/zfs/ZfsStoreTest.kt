package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.protocol.resource.contentLanguage
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.davElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.w3c.dom.Element
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.time.Duration
import java.time.Instant
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZfsStoreTest {
    private val directory = createTestDirectory()
    private val store = ZfsStore(directory)
    private val file = ResourcePath(listOf("a"))

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private suspend fun put(text: String, check: (Resource?) -> Unit = {}) =
        store.put(file, null, emptyMap(), check = check) { it.write(ByteBuffer.wrap(text.toByteArray())) }

    @Test
    fun `a root that is not on ZFS is refused`() {
        assertFailsWith<IllegalArgumentException> { ZfsStore(Path.of("/proc")) }
    }

    @Test
    fun `replacing content keeps hard links and foreign attributes`() = runBlocking<Unit> {
        put("one")
        val path = directory.resolve("a")
        Files.createLink(directory.resolve("b"), path)
        Files.setAttribute(path, "user:other", ByteBuffer.wrap("kept".toByteArray()))
        put("two")
        assertEquals("two", directory.resolve("b").readText())
        assertEquals("kept", String(Files.getAttribute(path, "user:other") as ByteArray))
    }

    @Test
    fun `a failed upload changes nothing and leaves nothing behind`() = runBlocking<Unit> {
        put("one")
        assertFailsWith<IllegalStateException> {
            store.put(file, null, emptyMap(), check = {}) {
                it.write(ByteBuffer.wrap("tw".toByteArray()))
                error("connection lost")
            }
        }
        assertEquals("one", directory.resolve("a").readText())
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `every overwrite gets a new entity tag`() = runBlocking<Unit> {
        val tags = (1..200).map { put("%03d".format(it)).resource.etag }
        assertEquals(tags.size, tags.toSet().size)
    }

    @Test
    fun `only one of several concurrent creations succeeds`() = runBlocking<Unit> {
        repeat(20) {
            val results = (1..8).map { n ->
                async(Dispatchers.IO) { runCatching { put("$n") { existing -> check(existing == null) } } }
            }.awaitAll()
            assertEquals(1, results.count { it.isSuccess })
            store.delete(file) {}
        }
    }

    @Test
    fun `concurrent overwrites do not mix`() = runBlocking<Unit> {
        val size = 300_000
        put("0")
        repeat(10) {
            ('a'..'h').map { c -> async(Dispatchers.IO) { put(c.toString().repeat(size)) } }.awaitAll()
            val text = directory.resolve("a").readText()
            assertEquals(size, text.length)
            assertEquals(1, text.toSet().size)
        }
    }

    @Test
    fun `deleting a collection removes symlinks but not their targets`() = runBlocking<Unit> {
        directory.resolve("target").writeText("x")
        val collection = Files.createDirectory(directory.resolve("c"))
        Files.createSymbolicLink(collection.resolve("link"), directory.resolve("target"))
        assertEquals(emptyList(), store.delete(ResourcePath(listOf("c"))) {})
        assertEquals("x", directory.resolve("target").readText())
    }

    private fun path(name: String) = ResourcePath(name.split('/'))

    @Test
    fun `only one of several concurrent moves takes a free name`() = runBlocking<Unit> {
        repeat(20) {
            val sources = (1..8).map { "s$it" }
            sources.forEach { directory.resolve(it).writeText(it) }
            val winners = sources.map { source ->
                async(Dispatchers.IO) {
                    runCatching { store.move(path(source), path("t")) { _, existing -> check(existing == null) } }
                }
            }.awaitAll().withIndex().filter { it.value.isSuccess }.map { sources[it.index] }
            assertEquals(directory.resolve("t").readText(), winners.single())
            val remaining = directory.listDirectoryEntries().map { it.name }
            assertEquals((sources - winners.toSet() + "t").toSet(), remaining.toSet())
            directory.listDirectoryEntries().forEach { Files.delete(it) }
        }
    }

    @Test
    fun `crossing moves do not deadlock`() = runBlocking<Unit> {
        val names = (1..6).map { "n$it" }
        names.forEach { directory.resolve(it).writeText(it) }
        withTimeout(30_000) {
            (1..400).map { i ->
                val from = path(names[i % names.size])
                val to = path(names[(i * 5 + 1) % names.size])
                async(Dispatchers.IO) { runCatching { store.move(from, to) { _, _ -> } } }
            }.awaitAll()
        }
    }

    @Test
    fun `a copy has foreign attributes and is not a hard link`() = runBlocking<Unit> {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:other", ByteBuffer.wrap("kept".toByteArray()))
        store.copy(file, path("b"), true) { _, _ -> }
        assertEquals("kept", String(Files.getAttribute(directory.resolve("b"), "user:other") as ByteArray))
        assertEquals(1, Files.getAttribute(directory.resolve("b"), "unix:nlink"))
    }

    @Test
    fun `symlinks are not copied or replaced`() = runBlocking<Unit> {
        Files.createDirectory(directory.resolve("c"))
        directory.resolve("c/a").writeText("x")
        Files.createSymbolicLink(directory.resolve("c/link"), directory.resolve("c/a"))
        store.copy(path("c"), path("d"), true) { _, _ -> }
        assertEquals(listOf("a"), directory.resolve("d").listDirectoryEntries().map { it.name })

        val transfers = listOf<suspend () -> Unit>(
            { store.copy(path("c/a"), path("c/link"), true) { _, _ -> } },
            { store.move(path("c/a"), path("c/link")) { _, _ -> } },
        )
        for (transfer in transfers) {
            assertEquals(StoreException.Reason.NameNotAllowed, assertFailsWith<StoreException> { transfer() }.reason)
        }
        assertEquals(setOf("a", "link"), directory.resolve("c").listDirectoryEntries().map { it.name }.toSet())
    }

    @Test
    fun `moving a file onto its own hard link leaves only that one`() = runBlocking<Unit> {
        put("x")
        Files.createLink(directory.resolve("b"), directory.resolve("a"))
        assertFalse(store.move(file, path("b")) { _, _ -> }.created)
        assertEquals(listOf("b"), directory.listDirectoryEntries().map { it.name })
        assertEquals("x", directory.resolve("b").readText())
    }

    @Test
    fun `a copy that cannot replace the content puts the attributes back`() = runBlocking<Unit> {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:new", ByteBuffer.wrap("new".toByteArray()))
        // Linux does not let anyone write to a program while it runs.
        val program = Files.copy(Path.of("/bin/sleep").toRealPath(), directory.resolve("sleep"))
        program.toFile().setExecutable(true)
        Files.setAttribute(program, "user:old", ByteBuffer.wrap("old".toByteArray()))
        val size = Files.size(program)
        val process = ProcessBuilder(program.toString(), "60").start()
        try {
            val failure = store.copy(file, path("sleep"), true) { _, _ -> }.failures.single()
            assertEquals(path("sleep"), failure.path)
            assertTrue(process.isAlive)
        } finally {
            process.destroyForcibly().waitFor()
        }
        val attributes = Files.getFileAttributeView(program, UserDefinedFileAttributeView::class.java).list()
        assertEquals(listOf("old"), attributes)
        assertEquals(size, Files.size(program))
        assertEquals(setOf("a", "sleep"), directory.listDirectoryEntries().map { it.name }.toSet())
    }

    @Test
    fun `crossing copies and uploads do not deadlock or mix`() = runBlocking<Unit> {
        val names = (1..8).map { "n$it" }
        for (collection in listOf("c", "d")) {
            Files.createDirectory(directory.resolve(collection))
            for (name in names) directory.resolve("$collection/$name").writeText(collection.repeat(50_000))
        }
        withTimeout(60_000) {
            (1..120).map { i ->
                async(Dispatchers.IO) {
                    val (from, to) = if (i % 2 == 0) "c" to "d" else "d" to "c"
                    if (i % 3 == 0) {
                        val content = ByteBuffer.wrap("e".repeat(50_000).toByteArray())
                        store.put(path("$to/${names[i % 8]}"), null, emptyMap(), check = {}) { it.write(content) }
                    } else {
                        assertEquals(emptyList(), store.copy(path(from), path(to), true) { _, _ -> }.failures)
                    }
                }
            }.awaitAll()
        }
        for (collection in listOf("c", "d")) {
            val files = directory.resolve(collection).listDirectoryEntries()
            assertEquals(names, files.map { it.name }.sorted())
            for (file in files) {
                val text = file.readText()
                assertEquals(50_000 to 1, text.length to text.toSet().size)
            }
        }
    }

    @Test
    fun `an ID stays with the file, whatever another program does`() = runBlocking<Unit> {
        put("x")
        val id = store.find(file)!!.id
        store.updateProperties(file) { property("p", "1") }
        assertEquals(0, ProcessBuilder("cp", "-a", "a", "copy").directory(directory.toFile()).start().waitFor())
        assertNotEquals(id, store.find(path("copy"))!!.id)
        Files.move(directory.resolve("a"), directory.resolve("renamed"))
        assertEquals(id, ZfsStore(directory).find(path("renamed"))!!.id)
        put("y")
        assertNotEquals(id, store.find(file)!!.id)
    }

    @Test
    fun `an ID is not given for something else that has taken the path`() = runBlocking<Unit> {
        val resource = put("x").resource
        val replaced = store.find(file)!!
        Files.delete(directory.resolve("a"))
        assertNull(resource.id)
        put("y")
        assertNull(replaced.id)
    }

    @Test
    fun `only one of several concurrent bindings takes a free name`() = runBlocking<Unit> {
        val sources = (1..8).map { "s$it" }
        sources.forEach { directory.resolve(it).writeText(it) }
        repeat(20) { round ->
            val winners = sources.map { source ->
                async(Dispatchers.IO) {
                    runCatching { store.bind(path(source), path("t$round")) { _, existing -> check(existing == null) } }
                }
            }.awaitAll().withIndex().filter { it.value.isSuccess }.map { sources[it.index] }
            assertEquals(directory.resolve("t$round").readText(), winners.single())
        }
        assertEquals(28, directory.listDirectoryEntries().size)
    }

    private suspend fun redirect() = store.findRedirect(file)?.redirect

    @Test
    fun `a redirect is an empty file with one attribute, which other programs can write`() = runBlocking<Unit> {
        store.createRedirect(file, Redirect("/b?c", isPermanent = true))
        assertEquals("permanent /b?c", attribute("kdav.redirect"))
        assertEquals(0, Files.size(directory.resolve("a")))
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
        for ((text, expected) in mapOf(
            "temporary http://example.com/\n" to Redirect("http://example.com/", isPermanent = false),
            "permanent " to Redirect("", isPermanent = true),
            // A header must not be able to contain any of these.
            "temporary /a\r\nX: y" to null,
            "temporary a b" to null,
            "forever /b" to null,
            "temporary" to null,
            "" to null,
        )) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.redirect", ByteBuffer.wrap(text.toByteArray()))
            assertEquals(expected, redirect(), text)
            assertEquals(expected, store.find(file)!!.redirect, text)
        }
    }

    @Test
    fun `content that another program puts in a redirect can be reached`() = runBlocking<Unit> {
        store.createRedirect(file, Redirect("/b", isPermanent = false))
        directory.resolve("a").writeText("content")
        assertNull(redirect())
        val resource = store.find(file)!!
        assertNull(resource.redirect)
        assertNotNull(resource.etag)
        assertEquals("content", store.open(file).stream.use { it.readBytes().decodeToString() })
        // It does not become a redirect again when it is next empty.
        put("")
        assertNull(redirect())
        assertNull(attribute("kdav.redirect"))
    }

    @Test
    fun `a redirect is found on the way to a path`() = runBlocking<Unit> {
        store.createCollection(path("c"))
        store.createRedirect(path("c/r"), Redirect("/b", isPermanent = false))
        for (name in listOf("c/r", "c/r/x", "c/r/x/y", "c/r/" + "x".repeat(300))) {
            assertEquals(path("c/r"), store.findRedirect(path(name))?.path, name)
        }
        for (name in listOf("c", "c/x", "x/r", ".zfs/r", "x".repeat(300))) {
            assertNull(store.findRedirect(path(name)), name)
        }
        assertNull(store.findRedirect(ResourcePath(emptyList())))
        Files.createSymbolicLink(directory.resolve("link"), directory.resolve("c"))
        assertNull(store.findRedirect(path("link/r")))
    }

    @Test
    fun `a refused copy leaves nothing behind`() = runBlocking<Unit> {
        put("x")
        var checks = 0
        assertFailsWith<IllegalStateException> {
            store.copy(file, path("b"), true) { _, _ -> check(++checks < 2) } // passes, then fails after copying
        }
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
    }

    @Test
    fun `an unreadable file is forbidden`() = runBlocking<Unit> {
        put("x")
        directory.resolve("a").toFile().setReadable(false)
        val error = assertFailsWith<StoreException> { store.open(file) }
        assertEquals(StoreException.Reason.NotPermitted, error.reason)
    }

    private fun property(name: String, text: String) = dav(name).let { mapOf(it to davElement(it, text)) }

    @Test
    fun `properties do not disappear while they are being changed`() = runBlocking<Unit> {
        put("x")
        store.updateProperties(file) { property("p", "") }
        val writer = launch(Dispatchers.IO) {
            var size = 1
            while (isActive) {
                size = size * 7 % 5_003 // both longer and shorter than the one before
                store.updateProperties(file) { property("p", "x".repeat(size)) }
            }
        }
        val missing = (1..4).map {
            async(Dispatchers.IO) { (1..3_000).count { store.find(file)!!.properties.isEmpty() } }
        }.awaitAll().sum()
        writer.cancelAndJoin()
        assertEquals(0, missing)
    }

    @Test
    fun `concurrent property updates are all kept`() = runBlocking<Unit> {
        put("x")
        val names = (1..100).map { "p$it" }
        names.map { name ->
            async(Dispatchers.IO) { store.updateProperties(file) { it.properties + property(name, name) } }
        }.awaitAll()
        assertEquals(names.map { dav(it) }.toSet(), store.find(file)!!.properties.keys)
    }

    @Test
    fun `properties can be as big as ZFS can replace atomically`() = runBlocking<Unit> {
        put("x")
        store.updateProperties(file) { property("p", "") }
        val room = 32 * 1024 - (Files.getAttribute(directory.resolve("a"), "user:kdav.properties") as ByteArray).size
        store.updateProperties(file) { property("p", "x".repeat(room)) }
        val error = assertFailsWith<StoreException> {
            store.updateProperties(file) { property("p", "y".repeat(room + 1)) }
        }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals("x".repeat(room), store.find(file)!!.properties.values.single().textContent)
    }

    private fun language(value: String) = mapOf(CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, value))

    private fun attribute(name: String): String? {
        val path = directory.resolve("a")
        val view = Files.getFileAttributeView(path, UserDefinedFileAttributeView::class.java)
        return if (name in view.list()) String(Files.getAttribute(path, "user:$name") as ByteArray) else null
    }

    @Test
    fun `the language is shared with other programs`() = runBlocking<Unit> {
        put("x")
        store.updateProperties(file) { language("en-AU") + property("p", "1") }
        assertEquals("en-AU", attribute("xdg.language"))
        assertFalse("en-AU" in attribute("kdav.properties")!!)

        Files.setAttribute(directory.resolve("a"), "user:xdg.language", ByteBuffer.wrap("mi\n".toByteArray()))
        assertEquals("mi", store.find(file)!!.contentLanguage)

        store.updateProperties(file) { it.properties - CONTENT_LANGUAGE }
        assertNull(attribute("xdg.language"))
        assertEquals(setOf(dav("p")), store.find(file)!!.properties.keys)
    }

    @Test
    fun `an unusable language from another program is ignored but kept`() = runBlocking<Unit> {
        put("x")
        Files.setAttribute(directory.resolve("a"), "user:xdg.language", ByteBuffer.wrap("en_AU.UTF-8".toByteArray()))
        store.updateProperties(file) { it.properties + property("p", "1") }
        assertEquals(setOf(dav("p")), store.find(file)!!.properties.keys)
        assertEquals("en_AU.UTF-8", attribute("xdg.language"))
    }

    @Test
    fun `if the language cannot be stored the other properties are put back`() = runBlocking<Unit> {
        put("x")
        for (before in listOf(emptyMap(), language("en") + property("p", "1"))) {
            store.updateProperties(file) { before }
            val attributes = listOf("xdg.language", "kdav.properties").map { attribute(it) }
            val error = assertFailsWith<StoreException> {
                store.updateProperties(file) { language("en" + ", en".repeat(20_000)) + property("p", "2") }
            }
            assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
            assertEquals(attributes, listOf("xdg.language", "kdav.properties").map { attribute(it) })
        }
    }

    @Test
    fun `content is not replaced if its properties do not fit`() = runBlocking<Unit> {
        put("one")
        val tooBig = property("p", "x".repeat(40_000))
        assertFailsWith<StoreException> {
            store.put(file, null, tooBig, check = {}) { it.write(ByteBuffer.wrap("two".toByteArray())) }
        }
        assertEquals("one", directory.resolve("a").readText())
    }

    @Test
    fun `damaged properties are not overwritten and do not stop a listing`() = runBlocking<Unit> {
        put("x")
        val path = directory.resolve("a")
        Files.setAttribute(path, "user:kdav.properties", ByteBuffer.wrap("junk".toByteArray()))
        assertEquals(emptyMap(), store.members(ResourcePath(emptyList())).single().resource.properties)
        assertFailsWith<IllegalStateException> { store.updateProperties(file) { property("p", "1") } }
        assertEquals("junk", String(Files.getAttribute(path, "user:kdav.properties") as ByteArray))
    }

    private fun request(isExclusive: Boolean = true, owner: Element? = null) =
        LockRequest(isExclusive, isInfinite = true, owner, Duration.ofMinutes(1))

    private suspend fun lock(
        path: ResourcePath = file,
        store: ZfsStore = this.store,
        request: LockRequest = request(),
    ) = store.lock(path, request) {}.lock

    private suspend fun tokens(path: ResourcePath = file) = store.find(path)!!.locks.map { it.token }

    @Test
    fun `locks survive a restart`() = runBlocking<Unit> {
        val names = listOf("a", "50% of ü?#&", "tab\tand\u0001control")
        for (name in names) {
            val path = path(name)
            val lock = lock(path)
            val found = ZfsStore(directory).find(path)!!.locks.single()
            assertEquals(lock.token, found.token)
            assertEquals(path.segments, found.root.segments)
            assertEquals(lock.expires, found.expires)
        }
    }

    @Test
    fun `a lock expires unless it is refreshed`() = runBlocking<Unit> {
        var now = Instant.parse("2026-01-01T00:00:00Z")
        val store = ZfsStore(directory, clock = { now })
        val token = lock(store = store).token
        now += Duration.ofSeconds(59)
        assertEquals(Duration.ofSeconds(1), store.find(file)!!.locks.single().remaining)
        assertTrue(store.refreshLock(file, token, Duration.ofMinutes(2)))
        now += Duration.ofSeconds(119)
        assertFailsWith<LockedException> { store.delete(file) {} }
        now += Duration.ofSeconds(1)
        assertEquals(emptyList(), store.find(file)!!.locks)
        assertFalse(store.refreshLock(file, token, Duration.ofMinutes(2)))
        assertFalse(store.unlock(file, token))
        assertEquals(emptyList(), store.delete(file) {})
    }

    @Test
    fun `a lock that another program copied or renamed does not count`() = runBlocking<Unit> {
        val token = lock().token
        val locks = Files.getAttribute(directory.resolve("a"), "user:kdav.locks") as ByteArray
        directory.resolve("copy").writeText("x")
        Files.setAttribute(directory.resolve("copy"), "user:kdav.locks", ByteBuffer.wrap(locks))
        assertEquals(emptyList(), tokens(path("copy")))
        assertEquals(listOf(token), tokens())
        Files.move(directory.resolve("a"), directory.resolve("renamed"))
        assertEquals(emptyList(), tokens(path("renamed")))
    }

    @Test
    fun `a lock covers every hard link to a file`() = runBlocking<Unit> {
        put("x")
        Files.createLink(directory.resolve("b"), directory.resolve("a"))
        val token = lock().token
        assertEquals(listOf(token), tokens(path("b")))
        assertFailsWith<LockedException> { store.updateProperties(path("b")) { emptyMap() } }
        assertTrue(store.unlock(path("b"), token))
        assertEquals(emptyList(), tokens())
    }

    private suspend fun lockCollection(name: String): String {
        if (store.find(path(name)) == null) store.createCollection(path(name))
        return lock(path(name)).token
    }

    @Test
    fun `a lock on a collection covers hard links that another program made`() = runBlocking<Unit> {
        put("x")
        store.createCollection(path("c"))
        Files.createLink(directory.resolve("c/b"), directory.resolve("a"))
        val token = lockCollection("c")
        assertEquals(listOf(token), tokens())
        // The path that was recorded no longer leads to the file.
        Files.delete(directory.resolve("c/b"))
        directory.resolve("c/b").writeText("other")
        Files.createLink(directory.resolve("d"), directory.resolve("a"))
        assertEquals(emptyList(), tokens())
        assertEquals(listOf(token), tokens(path("c/b")))
    }

    @Test
    fun `old paths of a file make way for new ones`() = runBlocking<Unit> {
        put("x")
        lockCollection("c").also { store.unlock(path("c"), it) }
        // Each takes more than 200 bytes to record, and there is room for 8K.
        for (i in 1..60) {
            val name = "c/$i-" + "x".repeat(200)
            store.bind(file, path(name)) { _, _ -> }
            val token = lockCollection("c")
            assertEquals(listOf(token), tokens(), name)
            store.unlock(path("c"), token)
            store.unbind(path(name))
        }
        for (i in 1..60) store.bind(file, path("c/$i-" + "x".repeat(200))) { _, _ -> }
        val error = assertFailsWith<MemberException> { lockCollection("c") }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals(emptyList(), tokens())
    }

    @Test
    fun `damaged records of a file's paths are ignored`() = runBlocking<Unit> {
        put("x")
        store.createCollection(path("c"))
        store.bind(file, path("c/b")) { _, _ -> }
        for (content in listOf("%zz", "../a", "", "\u0000")) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.bindings", ByteBuffer.wrap(content.toByteArray()))
            assertEquals(emptyList(), tokens())
            val token = lockCollection("c")
            assertEquals(listOf(token), tokens())
            store.unlock(path("c"), token)
        }
    }

    @Test
    fun `only one of several concurrent locks is granted`() = runBlocking<Unit> {
        repeat(20) { round ->
            val path = path("new$round")
            val results = List(8) { async(Dispatchers.IO) { runCatching { lock(path) } } }.awaitAll()
            assertEquals(listOf(results.single { it.isSuccess }.getOrThrow().token), tokens(path))
            assertTrue(results.mapNotNull { it.exceptionOrNull() }.all { it is LockedException && it.isConflict })
        }
        assertEquals(20, directory.listDirectoryEntries().size)
    }

    @Test
    fun `a lock granted during an upload stops it`() = runBlocking<Unit> {
        for (name in listOf("a", "new")) {
            if (name == "a") put("one")
            assertFailsWith<LockedException> {
                store.put(path(name), null, emptyMap(), check = {}) {
                    it.write(ByteBuffer.wrap("two".toByteArray()))
                    lock(path(name))
                }
            }
            assertEquals(if (name == "a") "one" else "", directory.resolve(name).readText())
        }
    }

    @Test
    fun `damaged locks are ignored and can be replaced`() = runBlocking<Unit> {
        put("x")
        for (content in listOf("junk", "<D:lockdiscovery xmlns:D='DAV:'><D:activelock/></D:lockdiscovery>")) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.locks", ByteBuffer.wrap(content.toByteArray()))
            assertEquals(emptyList(), tokens())
            val token = lock().token
            assertEquals(listOf(token), tokens())
            store.unlock(file, token)
        }
    }

    @Test
    fun `an owner that cannot be stored is refused and other locks stay`() = runBlocking<Unit> {
        put("x")
        val token = lock(request = request(isExclusive = false)).token
        // XML nested deeper than kdav will read.
        val nested = davElement(dav("owner"), "")
        var innermost = nested
        repeat(198) {
            innermost = innermost.appendChild(nested.ownerDocument.createElementNS("DAV:", "D:x")) as Element
        }
        for (owner in listOf(davElement(dav("owner"), "x".repeat(20_000)), nested)) {
            val error = assertFailsWith<StoreException> { lock(request = request(isExclusive = false, owner)) }
            assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
            assertEquals(listOf(token), tokens())
        }
    }

    @Test
    fun `locking changes neither the entity tag nor the modification time`() = runBlocking<Unit> {
        val before = put("x").resource
        val token = lock().token
        store.unlock(file, token)
        val after = store.find(file)!!
        assertEquals(before.etag, after.etag)
        assertEquals(before.modified, after.modified)
        assertNull(attribute("kdav.locks"))
    }

    @Test
    fun `a collection whose properties do not fit is not created`() = runBlocking<Unit> {
        val error = assertFailsWith<StoreException> { store.createCollection(file, property("p", "x".repeat(40_000))) }
        assertEquals(StoreException.Reason.InsufficientStorage, error.reason)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `only one of several concurrent collections with properties is created`() = runBlocking<Unit> {
        repeat(20) { round ->
            val results = List(8) { i ->
                async(Dispatchers.IO) { runCatching { store.createCollection(path("c$round"), property("p", "$i")) } }
            }.awaitAll()
            val winner = results.indexOf(results.single { it.isSuccess })
            assertEquals("$winner", store.find(path("c$round"))!!.properties.values.single().textContent)
            val reasons = results.mapNotNull { it.exceptionOrNull() }.map { (it as StoreException).reason }.toSet()
            assertEquals(setOf(StoreException.Reason.AlreadyExists), reasons)
        }
        assertEquals(20, directory.listDirectoryEntries().size)
    }

    @Test
    fun `a collection with properties does not replace what another program made`() = runBlocking<Unit> {
        Files.createSymbolicLink(directory.resolve("link"), directory)
        for (name in listOf("link", "a")) {
            if (name == "a") Files.createDirectory(directory.resolve(name))
            assertFailsWith<StoreException> { store.createCollection(path(name), property("p", "1")) }
        }
        assertEquals(emptyMap(), store.find(file)!!.properties)
    }

    @Test
    fun `quota figures are those of the file system`() = runBlocking<Unit> {
        val quota = store.find(ResourcePath(emptyList()))!!.quota!!
        val fileStore = Files.getFileStore(directory)
        // Other tests are writing to the same dataset, so allow for some change.
        val tolerance = 64L * 1024 * 1024
        assertTrue(abs(quota.available - fileStore.usableSpace) < tolerance)
        assertTrue(abs(quota.used - (fileStore.totalSpace - fileStore.usableSpace)) < tolerance)
        put("x")
        assertNull(store.find(file)!!.quota)
    }

    @Test
    fun `a full disk and an exceeded quota are told apart`() = runBlocking<Unit> {
        put("one")
        val expected = mapOf(
            "No space left on device" to StoreException.Reason.DiskFull,
            "Disk quota exceeded" to StoreException.Reason.QuotaExceeded,
        )
        for ((message, reason) in expected) {
            // Java reports these as one or the other, depending on the operation.
            for (error in listOf(IOException(message), FileSystemException("a", null, message))) {
                val thrown = assertFailsWith<StoreException> {
                    store.put(file, null, emptyMap(), check = {}) { throw error }
                }
                assertEquals(reason, thrown.reason)
            }
        }
        assertEquals("one", directory.resolve("a").readText())
    }
}
