package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.fuse.FakeServer
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One request for several folders, which only kdav can answer. */
class ListsTest {
    /** Everything that a client receives, as text. */
    private class Received : ListsReceiver {
        val all = mutableListOf<String>()

        override fun ancestor(path: String, attributes: Attributes, quota: Quota?) {
            all += "above: $path ${quota?.available}"
        }

        override fun found(name: String, attributes: Attributes) {
            all += "found: $name"
        }

        override fun end() {
            all += "end"
        }

        override fun list(path: String, content: List<Pair<String, Attributes>>) {
            all += "list: $path ${content.map { it.first }}"
        }
    }

    private fun folder(href: String, properties: String = "") =
        FakeServer.resource(href, FakeServer.COLLECTION + properties)

    private fun lists(vararg lists: String) = "<k:lists xmlns:k=\"tag:bouckaert.io,2026:kdav\">" +
        lists.joinToString("") { "<k:list>$it</k:list>" } + "</k:lists>"

    /** What a client receives if it asks for `/a/b` on a server that sends these [parts]. */
    private fun received(vararg parts: String, root: String = "", more: MoreLists? = null): List<String> =
        FakeServer.always(FakeServer.multiStatus(*parts)).use {
            Received().apply { WebDavClient(it.url.resolve(root)).lists("/a/b", more, this) }.all
        }

    @Test
    fun `everything is told in its order`() {
        val quota = "<quota-available-bytes>5</quota-available-bytes>"
        val expected = listOf(
            "above: / 5", "above: /a null", "found: ", "found: c d", "end", "list: /a/b/c d [, x]", "list: /e []",
        )
        val answer = received(
            folder("/", quota), folder("/a/"), folder("/a/b/"), folder("/a/b/c%20d/"),
            lists(folder("/a/b/c%20d/") + FakeServer.resource("/a/b/c%20d/x"), folder("/e/")),
        )
        assertEquals(expected, answer)
    }

    @Test
    fun `the server can have the files anywhere`() {
        val answer = received(
            folder("/dav/"), folder("/dav/a/b/"), lists(folder("http://localhost/dav/c/"), folder("/other/c/")),
            root = "/dav",
        )
        assertEquals(listOf("above: / null", "found: ", "end", "list: /c []"), answer)
    }

    /** Something would be missing in there, and programs would take that for deleted. */
    @Test
    fun `a list that is not as it should be does not count`() {
        val good = folder("/e/")
        for (wrong in listOf(
            "", FakeServer.resource("/file"), folder("/d/") + FakeServer.resource("/d/x/y"),
            folder("/d/") + FakeServer.resource("/d/x%2Fy"), folder("/d/%2E%2E/"),
        )) {
            assertEquals(listOf("found: ", "end", "list: /e []"), received(folder("/a/b/"), lists(wrong, good)), wrong)
        }
    }

    @Test
    fun `what is not known is ignored`() {
        val more = "<x/><k:x xmlns:k=\"tag:bouckaert.io,2026:kdav\"><k:list/></k:x>"
        val inLists = lists(folder("/e/") + more).replace("<k:list>", "<k:other/><k:list>")
        assertEquals(listOf("found: ", "end", "list: /e []"), received(folder("/a/b/"), more, inLists))
    }

    @Test
    fun `the server is asked for what is needed`() = FakeServer.answering {
        if (it.method == "OPTIONS") FakeServer.empty(200, "DAV: 1, <https://bouckaert.io/kdav/lists>")
        else FakeServer.multiStatus(folder(it.target), lists())
    }.use {
        val client = WebDavClient(it.url)
        assertFalse(client.hasLists)
        client.learnFeatures()
        client.lists("/a/b", MoreLists(listOf("/c d", "/a"), isDeep = false, maxFiles = 7), Received())
        client.lists("/", MoreLists(emptyList(), isDeep = true, maxFiles = 7), Received())
        client.lists("/", null, Received())
        val (first, deep, plain) = it.requests.takeLast(3).map { request -> request.body }
        assertContains(first, "files=\"7\" depth=\"1\"><href xmlns=\"DAV:\">/c%20d/</href>")
        assertContains(first, "<ancestors ")
        assertContains(deep, "files=\"7\" depth=\"infinity\"></lists>")
        assertFalse("bouckaert" in plain, "nothing is above the first folder")
        assertTrue(client.hasLists)
    }
}
