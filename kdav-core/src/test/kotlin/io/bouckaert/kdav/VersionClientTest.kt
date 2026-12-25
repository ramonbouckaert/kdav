package io.bouckaert.kdav

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Compares versions with what RFC 3253 says they should be, after random requests. */
class VersionClientTest {
    @Test
    fun `random requests, 1`() = followRequests(Random(1))

    @Test
    fun `random requests, 2`() = followRequests(Random(2))

    @Test
    fun `random requests, 3`() = followRequests(Random(3))

    private data class State(val content: String, val property: String?)

    private class Expected(val url: String, val state: State, val predecessor: Expected?)

    private class History(var state: State) {
        val versions = mutableListOf<Expected>()
        var current: Expected? = null
        var isCheckedOut = false

        fun change(new: State) {
            state = new
            isCheckedOut = current != null
        }

        fun add(url: String) {
            current = Expected(url, state, current).also { versions += it }
            isCheckedOut = false
        }
    }

    private fun followRequests(random: Random) = webDavTest {
        val paths = listOf("/a", "/b")
        val files = mutableMapOf<String, History>()
        val deleted = mutableListOf<Expected>()
        var count = 0

        suspend fun act() {
            val path = paths.random(random)
            val file = files[path]
            count++
            when (random.nextInt(13)) {
                0, 1, 2 -> {
                    // Sometimes the content is the same as before.
                    val content = if (random.nextInt(4) == 0 && file != null) file.state.content else "v$count"
                    assertEquals(if (file == null) 201 else 204, status("PUT", path, body = content))
                    if (file == null) files[path] = History(State(content, null))
                    else file.change(file.state.copy(content = content))
                }
                3 -> if (file != null) {
                    val property = "<x xmlns='urn:x'>$count</x>"
                    proppatch(path, "<propertyupdate xmlns='DAV:'><set><prop>$property</prop></set></propertyupdate>")
                    file.change(file.state.copy(property = "$count"))
                }
                4 -> {
                    assertEquals(if (file == null) 404 else 200, status("VERSION-CONTROL", path))
                    if (file != null && file.current == null) file.add(assertNotNull(checkedIn(path)))
                }
                5, 6, 7 -> if (file?.isCheckedOut == true) file.add(checkIn(path)) else {
                    assertEquals(if (file == null) 404 else 409, status("CHECKIN", path))
                }
                8, 9 -> file?.versions?.randomOrNull(random)?.let { version ->
                    val isAllowed = !file.isCheckedOut
                    assertEquals(if (isAllowed) 207 else 409, update(path, version.url).status.value)
                    if (isAllowed) {
                        file.state = version.state
                        file.current = version
                    }
                }
                10 -> {
                    snapshot("$count")
                    for ((other, history) in files.filterValues { it.current == null || it.isCheckedOut }) {
                        history.add(assertNotNull(checkedIn(other)))
                    }
                }
                11 -> if (file != null) unlock(path, lockToken(path))
                12 -> if (file != null) {
                    assertEquals(204, status("DELETE", path))
                    deleted += files.remove(path)!!.versions
                }
            }
        }

        repeat(40) {
            act()
            for ((path, file) in files) {
                val current = file.current?.url
                assertEquals(current.takeUnless { file.isCheckedOut }, checkedIn(path), "$count $path")
                assertEquals(current.takeIf { file.isCheckedOut }, checkedOut(path), "$count $path")
                if (current == null) continue
                val tree = versionTree(path, "<predecessor-set/><successor-set/><x xmlns='urn:x'/>")
                assertEquals(file.versions.map { it.url }, tree.hrefs, "$count $path")
                for (version in file.versions) {
                    fun hrefs(name: String) =
                        tree.properties(version.url).getValue(davName(name)).childElements.map { it.textContent }
                    assertEquals(listOfNotNull(version.predecessor?.url), hrefs("predecessor-set"), "$count $path")
                    val successors = file.versions.filter { it.predecessor === version }.map { it.url }
                    assertEquals(successors, hrefs("successor-set"), "$count $path")
                    val property = tree.properties(version.url).entries.find { it.key.localPart == "x" }
                    assertEquals(version.state.property, property?.value?.textContent, "$count $path")
                }
                assertEquals(file.state.content, text(path))
            }
            (files.values.flatMap { it.versions } + deleted).randomOrNull(random)
                ?.let { assertEquals(it.state.content, text(it.url), "$count ${it.url}") }
        }
        val urls = (files.values.flatMap { it.versions } + deleted).map { it.url }
        assertEquals(urls.size, urls.toSet().size)
    }
}
