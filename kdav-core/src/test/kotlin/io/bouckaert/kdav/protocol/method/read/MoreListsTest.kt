package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.BodyInParts
import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Part
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.userAt
import io.bouckaert.kdav.webDavTest
import io.bouckaert.kdav.xml.children
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transform
import org.w3c.dom.Element
import javax.xml.namespace.QName
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** What kdav can put into the answer to a PROPFIND besides the standard's, so that clients need fewer requests. */
class MoreListsTest {
    private fun kdav(name: String) = QName("tag:bouckaert.io,2026:kdav", name)

    /** Creates files, and folders where a path ends with a slash. */
    private fun WebDavTestScope.create(vararg paths: String) {
        for (path in paths) {
            val file = directory.resolve(path)
            if (path.endsWith("/")) file.createDirectories() else file.createFile()
        }
    }

    private fun body(more: String, properties: String = "<resourcetype/>") =
        "<propfind xmlns='DAV:' xmlns:k='tag:bouckaert.io,2026:kdav'><prop>$properties</prop>$more</propfind>"

    private fun lists(files: Any, depth: String, vararg hrefs: String) =
        "<k:lists files='$files' depth='$depth'>${hrefs.joinToString("") { "<href>$it</href>" }}</k:lists>"

    private suspend fun WebDavTestScope.ask(path: String, more: String, depth: String = "1"): Element {
        val response = send("PROPFIND", path, body(more)) { headers["Depth"] = depth }
        assertEquals(207, response.status.value)
        return parseXml(response.bodyAsBytes())
    }

    private fun Element.hrefs() =
        children(davName("response")).map { assertNotNull(it.child(davName("href"))).textContent }

    /** The URLs in each of the additional lists. Null if there is not even a place for them. */
    private fun Element.lists() = child(kdav("lists"))?.children(kdav("list"))?.map { it.hrefs().toSet() }

    // Ancestors

    @Test
    fun `the collections above come first, from the root on`() = webDavTest {
        create("a/b/c/", "a/b/c/file", "a/other")
        for (depth in listOf("0", "1")) {
            val members = listOf("/a/b/c/file").filter { depth == "1" }
            val hrefs = ask("/a/b/c/", "<k:ancestors/>", depth).hrefs()
            assertEquals(listOf("/", "/a/", "/a/b/", "/a/b/c/") + members, hrefs)
        }
        assertEquals(listOf("/", "/a/", "/a/other"), ask("/a/other", "<k:ancestors/>", "0").hrefs())
        assertEquals(listOf("/"), ask("/", "<k:ancestors/>", "0").hrefs())
        assertEquals(listOf("/a/b/c/"), ask("/a/b/c/", "", "0").hrefs(), "nobody has asked for them")
        assertEquals(404, status("PROPFIND", "/a/missing", body = body("<k:ancestors/>")))
    }

    @Test
    fun `the client can want to know something else about them`() = webDavTest {
        create("a/b/")
        val wanted = "<k:ancestors><prop><quota-used-bytes/></prop></k:ancestors>"
        val answer = propfind("/a/b/", "0", body(wanted))
        for (path in listOf("/", "/a/")) assertEquals(setOf(davName("quota-used-bytes")), answer.properties(path).keys)
        assertEquals(setOf(davName("resourcetype")), answer.properties("/a/b/").keys)
    }

    // Lists

    @Test
    fun `other folders are listed in the same answer`() = webDavTest {
        create("a/", "a/1", "a/in/", "a/in/2", "b c/", "b c/3", "empty/", "file")
        val answer = ask("/a/", lists(100, "1", "/b%20c/", "/missing/", "/file", "/empty", "http://other/a/", "%"))
        assertEquals(setOf("/a/", "/a/1", "/a/in/"), answer.hrefs().toSet())
        assertEquals(listOf(setOf("/b%20c/", "/b%20c/3"), setOf("/empty/")), answer.lists())
    }

    @Test
    fun `everything beneath comes in the order in which programs go through it`() = webDavTest {
        create("a/in/deep/", "a/in/deep/1", "a/2", "b/in/", "c/")
        val expected = listOf(
            setOf("/a/in/", "/a/in/deep/"), setOf("/a/in/deep/", "/a/in/deep/1"), // beneath the one that was asked for
            setOf("/b/", "/b/in/"), setOf("/b/in/"), setOf("/c/"),
        )
        assertEquals(expected, ask("/a/", lists(100, "infinity", "/b/", "/c/")).lists())
    }

    /** A client would take the rest for deleted. */
    @Test
    fun `a list is there with everything in it or not at all`() = webDavTest {
        create("a/", "b/", "b/1", "b/2", "c/", "d/")
        repeat(1200) { directory.resolve("d/$it").createFile() }
        fun hrefs(vararg names: String) = names.map { "/$it/" }.toTypedArray()
        val (b, c) = setOf("/b/", "/b/1", "/b/2") to setOf("/c/")
        val expected = listOf(
            4 to listOf(b, c), 3 to listOf(b), 2 to emptyList(), 0 to emptyList(),
        )
        for ((files, lists) in expected) {
            assertEquals(lists, ask("/a/", lists(files, "1", *hrefs("b", "c"))).lists(), "$files")
        }
        // What comes after one that is too large would come too late.
        assertEquals(listOf(b), ask("/a/", lists(1000, "1", *hrefs("b", "d", "c"))).lists())
        assertEquals(1201, ask("/a/", lists(1201, "1", *hrefs("d"))).lists()?.single()?.size)
        assertEquals(emptyList(), ask("/", lists(0, "infinity")).lists())
    }

    /** Otherwise the server could need any amount of memory. */
    @Test
    fun `there is a limit even if a client wants more`() = webDavTest {
        create("a/", "b/", "c/")
        repeat(10_000) { directory.resolve("b/$it").createFile() }
        assertEquals(emptyList(), ask("/a/", lists(Int.MAX_VALUE, "1", "/b/", "/c/")).lists())
        val missing = Array(10_000) { "/x" }
        assertEquals(emptyList(), ask("/a/", lists(Int.MAX_VALUE, "1", *missing, "/c/")).lists())
    }

    @Test
    fun `only the list of a folder can have others with it`() = webDavTest {
        create("a/b/", "file")
        val more = lists(100, "infinity", "/a/")
        for (depth in listOf("0", "infinity")) assertNull(ask("/", more, depth).lists())
        assertNull(ask("/file", more).lists())
        assertNull(ask("/", "").lists())
    }

    @Test
    fun `a request for lists has to make sense`() = webDavTest {
        val bodies = listOf("", -1, "many").map { lists(it, "1") } + listOf("0", "", "x").map { lists(5, it) }
        for (wrong in bodies) {
            assertEquals(400, status("PROPFIND", "/", "Depth" to "1", body = body(wrong)), wrong)
        }
    }

    /** It could be deleted or moved at any time. */
    @Test
    fun `a folder that cannot be listed is left out`() {
        fun broken(store: ResourceStore) = object : ResourceStore by store {
            override suspend fun membersInParts(path: ResourcePath, use: suspend (Flow<Part<Member>>) -> Unit) =
                if (path.name == "b") throw StoreException(StoreException.Reason.NotFound)
                else store.membersInParts(path, use)
        }
        webDavTest(wrap = ::broken) {
            create("a/", "b/", "c/")
            assertEquals(listOf(setOf("/c/")), ask("/a/", lists(100, "1", "/b/", "/c/")).lists())
        }
    }

    /** Neither what is above nor any other list may show more than the user could ask for alone. */
    @Test
    fun `nobody gets more than they may see`() = webDavTest(user = { userAt("a", "/a/b(/.*)?|/c/?") }) {
        create("a/b/in/", "a/secret/", "a/secret/file", "c/", "c/file", "d/", "d/file")
        suspend fun alone(path: String) = status("PROPFIND", path, "Depth" to "0", body = body(""))
        val answer = ask("/a/b/", "<k:ancestors/>" + lists(100, "infinity", "/a/", "/a/secret/", "/c/", "/d/"))
        for (path in listOf("/", "/a/")) assertEquals(alone(path) == 207, path in answer.hrefs(), path)
        val shown = answer.lists().orEmpty().flatten()
        assertTrue("/a/b/in/" in shown)
        for (path in listOf("/a/secret/", "/a/secret/file", "/d/", "/d/file")) assertFalse(path in shown, "$shown")
    }

    /** The first folder is what a program waits for, and the others are only a guess. */
    @Test
    fun `nobody waits for the other lists`() {
        fun slow(store: ResourceStore) = object : ResourceStore by store {
            override suspend fun membersInParts(path: ResourcePath, use: suspend (Flow<Part<Member>>) -> Unit) {
                if (path.name == "last") delay(1000.milliseconds)
                store.membersInParts(path, use)
            }
        }
        webDavTest(wrap = ::slow) {
            create("a/", "a/file", "b/", "last/")
            client.prepareRequest("/a/") {
                method = HttpMethod("PROPFIND")
                headers["Depth"] = "1"
                setBody(body(lists(100, "1", "/b/", "/last/")))
            }.execute { response ->
                BodyInParts.of(response, null).use { body ->
                    while ("lists" !in body.text) body.receive()
                    assertTrue("/a/file" in body.text)
                    while ("/b/" !in body.text) body.receive()
                    assertFalse("/last/" in body.text)
                    body.receiveAll()
                    assertTrue("/last/" in body.text)
                }
            }
        }
    }

    /** Nobody asks for more here. The server does not know how long the rest takes, so it waits only for a moment. */
    @Test
    fun `the start of a small folder comes although the rest takes long`() {
        val hasCome = CompletableDeferred<Unit>()
        fun slow(store: ResourceStore) = object : ResourceStore by store {
            override suspend fun membersInParts(path: ResourcePath, use: suspend (Flow<Part<Member>>) -> Unit) =
                store.membersInParts(path) { parts ->
                    use(
                        parts.transform {
                            emit(Part(it.items.take(1), isLast = false))
                            hasCome.await()
                            emit(Part(it.items.drop(1), isLast = true))
                        },
                    )
                }
        }
        webDavTest(wrap = ::slow) {
            create("1", "2")
            client.prepareRequest("/") {
                method = HttpMethod("PROPFIND")
                headers["Depth"] = "1"
            }.execute { response ->
                BodyInParts.of(response, null).use { body ->
                    fun count() = listOf("/1", "/2").count { "$it<" in body.text }
                    while (count() < 1) body.receive()
                    hasCome.complete(Unit)
                    body.receiveAll()
                    assertEquals(2, count())
                }
            }
        }
    }

    /** RFC 4918 section 17 has clients ignore what they do not know, but not all of them do. */
    @Test
    fun `whoever does not ask for more gets only what the standard has`() = webDavTest {
        create("a/b/")
        val text = send("PROPFIND", "/a/", body("")) { headers["Depth"] = "1" }.bodyAsText()
        assertFalse("tag:" in text, text)
    }
}
