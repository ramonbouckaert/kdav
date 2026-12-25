package io.bouckaert.kdav

import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import java.nio.file.Files
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Names on a dataset with `normalization`, where both ways to write `ü` lead to the same file, and with
 * `casesensitivity=insensitive`, if it has that too. Whichever name a request has, it must be for that one file.
 */
class NameSpellingTest {
    private val ignoresCase: Boolean

    init {
        check(Files.isWritable(namesRoot)) { "Name tests need a dataset at $namesRoot. See CLAUDE.md" }
        val directory = createTestDirectory(namesRoot)
        try {
            directory.resolve("\u00FC").writeText("")
            check(directory.resolve("u\u0308").exists()) { "The dataset at $namesRoot needs normalization=formD" }
            directory.resolve("a").writeText("")
            ignoresCase = directory.resolve("A").exists()
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /** Runs [test] for each way to have a name, with the one that something has and another that leads to it. */
    private fun forEachSpelling(test: suspend WebDavTestScope.(stored: String, other: String) -> Unit) {
        val spellings = listOf("\u00FC" to "u\u0308", "u\u0308" to "\u00FC", "\u212A" to "K", "K" to "\u212A") +
            if (ignoresCase) listOf("Read.me" to "READ.ME", "\u00DC" to "u\u0308") else emptyList()
        for ((stored, other) in spellings) webDavTest(dataset = namesRoot) {
            test("/" + stored.encodeURLPathPart(), "/" + other.encodeURLPathPart())
        }
    }

    private fun WebDavTestScope.names() = directory.listDirectoryEntries().map { it.name }.sorted()

    @Test
    fun `every spelling leads to the same file`() = forEachSpelling { stored, other ->
        assertEquals(201, status("PUT", stored, body = "one"))
        assertEquals("one", text(other))
        assertEquals(412, status("PUT", other, "If-None-Match" to "*", body = "x"))
        assertEquals(204, status("PUT", other, body = "two"))
        assertEquals("two", text(stored))
        assertEquals(1, names().size)
        // The answer has the URL that was asked for.
        assertEquals(listOf(other), propfind(other).hrefs)
        assertEquals(listOf("/", stored), propfind("/", "1").hrefs)

        assertEquals(204, status("DELETE", other))
        assertEquals(listOf(404, 404), listOf(stored, other).map { status("GET", it) })
        assertEquals(201, status("PUT", other, body = "three"))
        assertEquals("three", text(stored))
    }

    @Test
    fun `a lock protects a file from requests with another spelling`() = forEachSpelling { stored, other ->
        send("PUT", stored, "x")
        send("PUT", "/z", "z")
        val token = lockToken(stored)
        assertEquals(listOf(stored), activeLocks(other).map { it.root })
        assertEquals(423, status("PUT", other, body = "y"))
        assertEquals(423, status("DELETE", other))
        assertEquals(423, lock(other).status.value)
        assertEquals(423, transfer("MOVE", other, "/y").status.value)
        for (method in listOf("COPY", "MOVE")) assertEquals(423, transfer(method, "/z", other).status.value, method)
        assertEquals("x", text(stored))

        assertEquals(204, status("PUT", other, "If" to "(<$token>)", body = "y"))
        assertEquals(204, status("PUT", stored, "If" to "<$other> (<$token>)", body = "y"))
        assertEquals(204, unlock(other, token).status.value)
        assertEquals(204, status("DELETE", other))
    }

    @Test
    fun `a new file that is locked by one spelling is locked by all`() = forEachSpelling { stored, other ->
        val token = lockToken(stored)
        assertEquals(423, status("DELETE", other))
        assertEquals(204, status("DELETE", other, "If" to "(<$token>)"))
    }

    @Test
    fun `a lock in a collection counts for every spelling of the collection`() = forEachSpelling { stored, other ->
        send("MKCOL", stored)
        send("PUT", "$stored/a", "x")
        val member = lockToken("$stored/a")
        assertEquals(423, status("DELETE", "$other/a"))
        // The failure is reported at the URL that was asked for.
        assertEquals("HTTP/1.1 423 Locked", multiStatus(send("DELETE", other)).status("$other/a"))
        val moved = multiStatus(transfer("MOVE", other, "/y"))
        assertEquals("HTTP/1.1 423 Locked", moved.status("$other/a"))
        unlock("$other/a", member)

        lockToken(stored)
        for (method in listOf("PUT", "DELETE")) assertEquals(423, status(method, "$other/a", body = ""), method)
        assertEquals(423, status("PUT", "$other/b", body = "x"))
    }

    @Test
    fun `nothing can be copied or moved to another spelling of itself`() = forEachSpelling { stored, other ->
        for (create in listOf<suspend () -> Unit>({ send("PUT", stored, "x") }, { send("MKCOL", stored) })) {
            create()
            for (method in listOf("COPY", "MOVE")) {
                assertEquals(403, transfer(method, stored, other).status.value, method)
                assertEquals(403, transfer(method, other, stored).status.value, method)
            }
            assertEquals(207, status("PROPFIND", stored))
            send("DELETE", stored)
        }
        // Not even if the file has several paths.
        send("PUT", stored, "x")
        bind("/", "link", stored)
        assertEquals(403, transfer("MOVE", stored, other).status.value)
        assertEquals(2, names().size)
    }

    @Test
    fun `nothing can replace a collection that it is in`() = forEachSpelling { stored, other ->
        send("MKCOL", stored)
        send("PUT", "$stored/a", "x")
        send("PUT", "$stored/b", "x")
        for (method in listOf("COPY", "MOVE")) {
            assertEquals(403, transfer(method, "$stored/a", other).status.value, method)
        }
        assertEquals(403, transfer("MOVE", stored, "$other/c").status.value)
        assertEquals(403, transfer("MOVE", stored, "$other/c/d").status.value)
        assertEquals(listOf("a", "b"), members(stored).map { it.removePrefix("/") })
    }

    @Test
    fun `a copied collection replaces members with another spelling`() = forEachSpelling { stored, other ->
        for (path in listOf("/from", "/to")) send("MKCOL", path)
        send("PUT", "/from$other", "new")
        send("PUT", "/to$stored", "old")
        send("PUT", "/to/z", "old")
        assertEquals(204, transfer("COPY", "/from", "/to").status.value)
        assertEquals(listOf(stored), members("/to/").map { "/$it" })
        assertEquals("new", text("/to$stored"))
    }

    @Test
    fun `a member can be placed by any spelling`() = forEachSpelling { stored, other ->
        orderedCollection("/c", "a", stored.drop(1), "b")
        val names = listOf(stored, other).map { it.drop(1).decodeURLPart() }
        assertEquals(200, orderpatch("/c", place(names[1], "<first/>")).status.value)
        assertEquals(listOf(stored.drop(1), "a", "b"), members("/c/"))
        assertEquals(200, orderpatch("/c", place("b", after(names[1]))).status.value)
        assertEquals(listOf(stored.drop(1), "b", "a"), members("/c/"))
        assertEquals(204, status("PUT", "/c$other", "Position" to "last", body = "x"))
        assertEquals(listOf("b", "a", stored.drop(1)), members("/c/"))
    }

    @Test
    fun `a file has the same versions by any spelling`() = forEachSpelling { stored, other ->
        versionedFile(stored, "one")
        val first = checkedIn(other)!!
        nextVersion(other, "two")
        assertEquals("one", text(first))
        assertEquals(207, update(other, first).status.value)
        assertEquals("one", text(stored))
    }

    /** ZFS leaves this file in Linux's memory, and what is written to it would be lost. */
    @Test
    fun `a file that another program deleted by another spelling is gone`() = forEachSpelling { stored, other ->
        val names = listOf(stored, other).map { it.drop(1).decodeURLPart() }
        val (file, alias) = names.map { directory.resolve(it) }
        file.writeText("x")
        assertEquals("x", alias.readText())
        Files.delete(file)
        assertEquals(404, status("GET", other))
        val status = status("PUT", other, body = "y")
        assertTrue(status == 403 || text(stored) == "y", "$status")
    }

    @Test
    fun `reserved names are reserved however they are written`() = webDavTest(dataset = namesRoot) {
        directory.resolve(".kdav-upload-1").createDirectory()
        assertEquals(if (ignoresCase) 403 else 201, status("MKCOL", "/.KDAV-upload-1"))
        assertEquals(if (ignoresCase) 404 else 207, status("PROPFIND", "/.KDAV-upload-1"))
        assertEquals(404, status("PROPFIND", "/.kdav-upload-1"))
    }
}
