package io.bouckaert.kdav

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val EXECUTABLE_FILE = QName("http://apache.org/dav/props/", "executable")

/** The property `executable` of Apache's `mod_dav_fs`, which stands for the file's permission to execute. */
class ExecutableTest {
    private fun WebDavTestScope.file(path: String): Path = directory.resolve(path.trim('/'))

    private fun WebDavTestScope.mode(path: String): String =
        PosixFilePermissions.toString(Files.getPosixFilePermissions(file(path)))

    private fun WebDavTestScope.chmod(path: String, mode: String) {
        Files.setPosixFilePermissions(file(path), PosixFilePermissions.fromString(mode))
    }

    /** The value of the property, or null if it is not defined. */
    private suspend fun WebDavTestScope.executable(path: String): String? {
        val name = "<executable xmlns='${EXECUTABLE_FILE.namespaceURI}'/>"
        val result = propfind(path, body = "<propfind xmlns='DAV:'><prop>$name</prop></propfind>")
        return result.properties(result.hrefs.single())[EXECUTABLE_FILE]?.textContent
    }

    private fun set(value: String, others: String = "") =
        "<propertyupdate xmlns='DAV:'><set><prop><E:executable xmlns:E='${EXECUTABLE_FILE.namespaceURI}'>$value" +
            "</E:executable>$others</prop></set></propertyupdate>"

    /** The status that a PROPPATCH reports for the property. */
    private suspend fun WebDavTestScope.statusOfChange(path: String, body: String): Int {
        val result = proppatch(path, body)
        return listOf(200, 403, 409, 424, 507)
            .single { EXECUTABLE_FILE in result.properties(result.hrefs.single(), it) }
    }

    @Test
    fun `the property shows the permission of a file`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals("F", executable("/a"))
        for ((mode, value) in listOf("rwxr-xr-x" to "T", "rw-r-xr--" to "T", "rw-rw-rw-" to "F")) {
            chmod("/a", mode)
            assertEquals(value, executable("/a"), mode)
        }
        assertFalse(EXECUTABLE_FILE in propfind("/a").properties("/a"))
    }

    @Test
    fun `whoever can read a file can execute it once the property is set`() = webDavTest {
        send("PUT", "/a", "x")
        val expected = mapOf("rw-r--r--" to "rwxr-xr-x", "rw-r-----" to "rwxr-x---", "rw--w----" to "rwx-w----")
        for ((before, after) in expected) {
            chmod("/a", before)
            assertEquals(200, statusOfChange("/a", set("T")))
            assertEquals(after, mode("/a"))
            assertEquals("T", executable("/a"))
            assertEquals(200, statusOfChange("/a", set(" F ")))
            assertEquals(before, mode("/a"))
        }
        // Nobody else gets the permission if somebody has it already.
        chmod("/a", "rwxr--r--")
        assertEquals(200, statusOfChange("/a", set("T")))
        assertEquals("rwxr--r--", mode("/a"))
    }

    @Test
    fun `the content stays the same`() = webDavTest {
        send("PUT", "/a", "x")
        val before = send("HEAD", "/a").headers
        proppatch("/a", set("T"))
        val after = send("HEAD", "/a").headers
        for (name in listOf("ETag", "Last-Modified")) assertEquals(before[name], after[name], name)
        assertEquals(204, status("PUT", "/a", body = "y"))
        assertEquals("T", executable("/a"))
    }

    @Test
    fun `other values are refused and change nothing`() = webDavTest {
        send("PUT", "/a", "x")
        for (value in listOf("", "true", "TT")) assertEquals(409, statusOfChange("/a", set(value)), value)
        val remove = set("T").replace("set>", "remove>")
        assertEquals(409, statusOfChange("/a", remove))
        assertEquals(424, statusOfChange("/a", set("T", "<getetag/>")))
        assertEquals("F", executable("/a"))
        val token = lockToken("/a")
        assertEquals(423, status("PROPPATCH", "/a", body = set("T")))
        assertEquals(207, status("PROPPATCH", "/a", "If" to "(<$token>)", body = set("T")))
        assertEquals("T", executable("/a"))
    }

    @Test
    fun `nothing changes if the other properties cannot be stored`() = webDavTest {
        send("PUT", "/a", "x")
        val mode = mode("/a")
        assertEquals(507, statusOfChange("/a", set("T", "<big xmlns='urn:x'>${"x".repeat(40_000)}</big>")))
        assertEquals(mode, mode("/a"))
    }

    @Test
    fun `only files with content have the property`() = webDavTest {
        send("MKCOL", "/c")
        redirect("/ref", "/c/")
        assertEquals(null, executable("/c/"))
        assertEquals(403, statusOfChange("/c/", set("T")))
        val answer = send("PROPPATCH", "/ref", set("T")) { headers["Apply-To-Redirect-Ref"] = "T" }
        assertEquals(setOf(EXECUTABLE_FILE), multiStatus(answer).properties("/ref", 403).keys)
        val collection = set("T").replace("propertyupdate", "mkcol")
        val created = send("MKCOL", "/d", collection) { headers["Content-Type"] = "application/xml" }
        assertEquals(403, created.status.value)
        assertFalse(Files.exists(file("/d")))
    }

    @Test
    fun `a copy is executable if the original is`() = webDavTest {
        send("MKCOL", "/c")
        for (name in listOf("yes", "no")) send("PUT", "/c/$name", name)
        proppatch("/c/yes", set("T"))
        assertEquals(201, transfer("COPY", "/c/yes", "/file").status.value)
        assertEquals("T", executable("/file"))
        assertEquals(mode("/c/yes"), mode("/file"))
        assertEquals(201, transfer("COPY", "/c", "/d").status.value)
        assertEquals(listOf("T", "F"), listOf("/d/yes", "/d/no").map { executable(it) })

        // What is overwritten becomes the same.
        assertEquals(204, transfer("COPY", "/c/no", "/file").status.value)
        assertEquals("F", executable("/file"))
        send("DELETE", "/d/yes")
        send("PUT", "/d/yes", "old")
        proppatch("/d/no", set("T"))
        assertEquals(204, transfer("COPY", "/c", "/d").status.value)
        assertEquals(listOf("T", "F"), listOf("/d/yes", "/d/no").map { executable(it) })
        assertEquals(201, transfer("MOVE", "/c/yes", "/moved").status.value)
        assertEquals("T", executable("/moved"))
    }

    @Test
    fun `versions do not keep the permission`() = webDavTest {
        val first = versionedFile("/a", "one")
        proppatch("/a", set("T"))
        assertEquals(first, checkedIn("/a"))
        nextVersion("/a", "two")
        assertEquals("F", executable(first))
        assertEquals(207, update("/a", first).status.value)
        assertEquals("T", executable("/a"))
        assertEquals("one", text("/a"))
    }

    @Test
    fun `the property can be searched for`() = webDavTest {
        for (name in listOf("yes", "no")) send("PUT", "/$name", name)
        proppatch("/yes", set("T"))
        val name = "<executable xmlns='${EXECUTABLE_FILE.namespaceURI}'/>"
        val query = "<searchrequest xmlns='DAV:'><basicsearch><select><prop><getetag/></prop></select>" +
            "<from><scope><href>/</href><depth>infinity</depth></scope></from>" +
            "<where><eq><prop>$name</prop><literal>T</literal></eq></where></basicsearch></searchrequest>"
        val found = multiStatus(send("SEARCH", "/", query) { headers["Content-Type"] = "application/xml" })
        assertEquals(listOf("/yes"), found.hrefs)
        val names = propfind("/yes", body = "<propfind xmlns='DAV:'><propname/></propfind>").properties("/yes")
        assertTrue(EXECUTABLE_FILE in names)
    }
}
