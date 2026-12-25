package io.bouckaert.kdav.protocol.redirect

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** kdav's own choices in redirect references. RFC conformance is tested in `standards`. */
class RedirectsTest {
    @Test
    fun `a redirect says which scheme the client is using`() {
        for ((isSecure, scheme) in listOf(false to "http", true to "https")) webDavTest(isSecure = isSecure) {
            redirect("/ref", "/target")
            redirect("/elsewhere", "http://example.com/")
            val response = send("GET", "/ref") { headers["Host"] = "localhost" }
            assertEquals("$scheme://localhost/target", response.headers["Location"])
            assertEquals("http://example.com/", send("GET", "/elsewhere").headers["Location"])
            assertEquals("$scheme://localhost:80/target", propfind("/", "1").location("/ref"))
        }
    }

    @Test
    fun `a redirect works whatever characters the client leaves unencoded`() = webDavTest {
        for (name in listOf("a|b", "é", "[x]", "a^b", "p%25q")) {
            redirect("/$name", "target")
            val response = send("GET", "/$name/c|d") { headers["Host"] = "example.com" }
            assertEquals(302, response.status.value, name)
            assertTrue(response.headers["Location"]!!.startsWith("http://example.com/target/"), name)
        }
        for (host in listOf("bad host", "a/b", "a?b")) {
            assertEquals(400, status("GET", "/p%25q", "Host" to host))
            assertEquals(400, status("PROPFIND", "/", "Host" to host))
        }
    }

    @Test
    fun `a redirect does not look at the conditions of the request`() = webDavTest {
        redirect("/ref", "/target")
        val conditions =
            listOf("If" to "(<urn:x:y>)", "If" to "junk", "If-Match" to "\"x\"", "If-None-Match" to "*")
        for (condition in conditions) {
            assertEquals(302, status("PUT", "/ref", condition, body = "x"), "$condition")
        }
        assertEquals(412, status("DELETE", "/ref", conditions[0], "Apply-To-Redirect-Ref" to "T"))
        assertEquals("Apply-To-Redirect-Ref", send("GET", "/ref").headers["Vary"])
    }

    @Test
    fun `a redirect has no content to return`() = webDavTest {
        redirect("/ref", "/target")
        val prefer = "Prefer" to "return=representation"
        val toReference = "Apply-To-Redirect-Ref" to "T"
        val refused = transfer("MOVE", "/ref", "/new", prefer, toReference, "If-Match" to "\"x\"")
        val moved = transfer("MOVE", "/ref", "/new", prefer, toReference)
        for ((status, response) in listOf(412 to refused, 201 to moved)) {
            assertEquals(status, response.status.value)
            assertNull(response.headers["Preference-Applied"])
        }
        val names = propfind("/", "1", "<propfind xmlns='DAV:'><propname/></propfind>").properties("/").keys
        assertFalse(davName("reftarget") in names)
        val properties = multiStatus(send("PROPFIND", "/new") { headers["Apply-To-Redirect-Ref"] = "T" })
        val content = listOf("getetag", "getcontentlength", "getcontenttype").map { davName(it) }.toSet()
        assertEquals(emptySet(), properties.properties("/new").keys intersect content)
    }

    @Test
    fun `a copy over a redirect replaces it, and the other way round`() = webDavTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "y")
        redirect("/ref", "/target")
        assertEquals(204, transfer("COPY", "/a", "/ref").status.value)
        assertEquals("x", text("/ref"))
        redirect("/ref2", "/target")
        assertEquals(204, transfer("COPY", "/ref2", "/b", "Apply-To-Redirect-Ref" to "T").status.value)
        assertEquals("/target", send("GET", "/b").headers["Redirect-Ref"])
        assertEquals(409, transfer("COPY", "/a", "/ref2/a").status.value)
    }

    @Test
    fun `an upload does not replace a redirect that was created in the meantime`() {
        class ContestedStore(private val store: ResourceStore) : ResourceStore by store {
            override suspend fun put(
                path: ResourcePath,
                upload: Upload,
                lockTokens: Set<String>,
                position: Position?,
                check: (Resource?) -> Unit,
            ): PutResult {
                val contested = Upload(upload.contentType, upload.properties, upload.modified) {
                    upload.write(it)
                    store.createRedirect(path, Redirect("/target", isPermanent = false))
                }
                return store.put(path, contested, lockTokens, position, check)
            }
        }
        webDavTest(wrap = { ContestedStore(it) }) {
            assertEquals(403, status("PUT", "/a", body = "x"))
            assertEquals("/target", send("GET", "/a").headers["Redirect-Ref"])
        }
    }

    @Test
    fun `reserved names cannot be redirects`() = webDavTest {
        for (name in listOf(".kdav-upload-x", ".zfs")) {
            val response = changeRedirect("MKREDIRECTREF", "/$name", "/target")
            assertEquals(403 to setOf("name-allowed"), response.status.value to conditions(response))
        }
    }

    @Test
    fun `a target that is too long for a header is refused`() = webDavTest {
        redirect("/long", "/" + "x".repeat(8000))
        assertEquals(8001, send("GET", "/long").headers["Redirect-Ref"]!!.length)
        for (length in listOf(9000, 900_000)) {
            assertEquals(507, changeRedirect("MKREDIRECTREF", "/new", "/" + "x".repeat(length)).status.value)
        }
        assertEquals(listOf("/", "/long"), propfind("/", "1").hrefs)
    }
}
