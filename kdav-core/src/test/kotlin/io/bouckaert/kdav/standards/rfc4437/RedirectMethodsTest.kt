package io.bouckaert.kdav.standards.rfc4437

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals

/** MKREDIRECTREF and UPDATEREDIRECTREF. */
class RedirectMethodsTest {
    private val toReference = "Apply-To-Redirect-Ref" to "T"
    private val creating = "MKREDIRECTREF"
    private val updating = "UPDATEREDIRECTREF"

    private suspend fun WebDavTestScope.assertRefused(status: Int, condition: String, response: HttpResponse) {
        assertEquals(status, response.status.value, condition)
        assertEquals(setOf(condition), conditions(response))
    }

    /** The status and Redirect-Ref header that a GET receives. */
    private suspend fun WebDavTestScope.redirection(path: String) =
        send("GET", path).let { it.status.value to it.headers["Redirect-Ref"] }

    @Test
    fun `6_1 the example of MKREDIRECTREF`() = webDavTest("/~whitehead/dav") {
        val body = """<?xml version="1.0" encoding="utf-8" ?>
            <D:mkredirectref xmlns:D="DAV:">
              <D:reftarget>
                <D:href>/i-d/draft-webdav-protocol-08.txt</D:href>
              </D:reftarget>
            </D:mkredirectref>"""
        val path = "/~whitehead/dav/spec08.ref"
        val response = send(creating, path, body) {
            headers["Host"] = "www.example.com"
            headers["Content-Type"] = "text/xml; charset=\"utf-8\""
        }
        assertEquals(201, response.status.value)
        assertEquals("", response.bodyAsText())

        val location = send("GET", path) { headers["Host"] = "www.example.com" }.headers["Location"]
        assertEquals("http://www.example.com/i-d/draft-webdav-protocol-08.txt", location)
        val names = "<propfind xmlns='DAV:'><prop><resourcetype/><redirect-lifetime/></prop></propfind>"
        val properties = multiStatus(send("PROPFIND", path, names) { headers["Apply-To-Redirect-Ref"] = "T" })
            .properties(path)
        assertEquals("redirectref", properties[davName("resourcetype")]!!.firstChild.localName)
        assertEquals("temporary", properties[davName("redirect-lifetime")]!!.firstChild.localName)
    }

    @Test
    fun `6 and 13_1 the lifetime decides the status`() = webDavTest {
        for ((lifetime, status) in mapOf(null to 302, "temporary" to 302, "permanent" to 301)) {
            redirect("/$lifetime", "/target", lifetime)
            assertEquals(status to "/target", redirection("/$lifetime"))
        }
    }

    @Test
    fun `6 and 7 the body must be the right XML element`() = webDavTest {
        redirect("/ref", "/target")
        val target = "<reftarget><href>/x</href></reftarget>"
        for ((method, path) in listOf(creating to "/new", updating to "/ref")) {
            val root = method.lowercase()
            for (body in listOf(
                "", "junk", "<$root>$target</$root>", "<other xmlns='DAV:'>$target</other>",
                "<$root xmlns='DAV:'><reftarget/></$root>",
                "<$root xmlns='DAV:'><reftarget><href>/x</href><href>/y</href></reftarget></$root>",
                "<$root xmlns='DAV:'>$target<redirect-lifetime/></$root>",
                "<$root xmlns='DAV:'>$target<redirect-lifetime><permanent/><temporary/></redirect-lifetime></$root>",
            )) assertEquals(400, status(method, path, toReference, body = body), "$method $body")
        }
        assertEquals(400, status(creating, "/new", body = "<mkredirectref xmlns='DAV:'/>"))
        assertEquals(404, send("GET", "/new").status.value)
        assertEquals(302 to "/target", redirection("/ref"))
    }

    @Test
    fun `6 resource-must-be-null`() = webDavTest {
        send("PUT", "/a", "x")
        send("MKCOL", "/c/")
        redirect("/ref", "/target")
        for (path in listOf("/", "/a", "/c", "/c/", "/ref")) {
            val response = changeRedirect(creating, path, "/new", null, toReference)
            assertRefused(409, "resource-must-be-null", response)
        }
        assertEquals("x", text("/a"))
        assertEquals(302 to "/target", redirection("/ref"))
    }

    @Test
    fun `6 parent-resource-must-be-non-null`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/missing/ref", "/a/ref")) {
            assertRefused(409, "parent-resource-must-be-non-null", changeRedirect(creating, path, "/target"))
        }
    }

    @Test
    fun `6 name-allowed`() = webDavTest {
        assertRefused(403, "name-allowed", changeRedirect(creating, "/" + "x".repeat(256), "/target"))
    }

    @Test
    fun `6 and 7 redirect-lifetime-supported`() = webDavTest {
        redirect("/ref", "/target")
        val condition = "redirect-lifetime-supported"
        assertRefused(403, condition, changeRedirect(creating, "/new", "/x", "eternal"))
        assertRefused(403, condition, changeRedirect(updating, "/ref", "/x", "eternal", toReference))
        assertEquals(404, send("GET", "/new").status.value)
        assertEquals(302 to "/target", redirection("/ref"))
    }

    @Test
    fun `6 and 7 legal-reftarget`() = webDavTest {
        redirect("/ref", "/target")
        val illegal = listOf(
            "a b", "%zz", "/%4", "é", "1a:b", "a_b:c", ":a", "http://a b/", "http://[::1/", "http://a:b/",
            "http://a@b@c/", "/a[b]", "/a\\b", "a#b#c", "/a|b", "/a^b", "/a`b", "/a{b}", "&quot;", "&lt;a&gt;",
            "/a&#10;b", "/a&#13;&#10;X: y",
        )
        for (target in illegal) {
            assertRefused(403, "legal-reftarget", changeRedirect(creating, "/new", target))
            assertRefused(403, "legal-reftarget", changeRedirect(updating, "/ref", target, null, toReference))
        }
        assertEquals(404, send("GET", "/new").status.value)
        assertEquals(302 to "/target", redirection("/ref"))
    }

    @Test
    fun `3 and 6 anything with a URI can be a target`() = webDavTest {
        val legal = listOf(
            "http://example.ca/art/inuit/", "http://[::1]:80/",
            "HTTPS://user:pw@example.ca:8443/a;b=c/%C3%A9?d=e&amp;f=/?#g/?",
            "mailto:someone@example.com", "urn:uuid:f81d4fae-7dec-11d0-a765-00a0c91e6bf6", "file:///etc/hosts",
            "ldap://[2001:db8::7]/c=GB?objectClass?one", "tel:+1-816-555-1212", "a+b-c.d:", "http://example.ca",
            "//example.ca/a", "/a:b", "a/b:c", "./a:b", "?a", "#a", "", "~!$&amp;'()*+,;=@",
        )
        for ((i, target) in legal.withIndex()) {
            redirect("/$i", target)
            assertEquals(302 to target.replace("&amp;", "&"), send("GET", "/$i").let {
                it.status.value to it.headers["Redirect-Ref"].orEmpty()
            })
        }
    }

    @Test
    fun `6 and 7 locked-update-allowed`() = webDavTest {
        send("MKCOL", "/c/")
        redirect("/c/ref", "/target")
        val conditions = setOf("locked-update-allowed", "lock-token-submitted")
        for (depth in listOf("0", "infinity")) {
            val token = lockToken("/c/", "Depth" to depth)
            val refused = changeRedirect(creating, "/c/$depth", "/x")
            assertEquals(423, refused.status.value)
            assertEquals(conditions, conditions(refused))
            redirect("/c/$depth", "/x", null, "If" to "</c/> (<$token>)")
            unlock("/c/", token)
        }

        val lock = lock("/c/ref", toReference)
        val token = activeLocks(lock).single().token
        val refused = changeRedirect(updating, "/c/ref", "/new", null, toReference)
        assertEquals(423, refused.status.value)
        assertEquals(conditions, conditions(refused))
        assertEquals(302 to "/target", redirection("/c/ref"))
        val allowed = changeRedirect(updating, "/c/ref", "/new", null, toReference, "If" to "(<$token>)")
        assertEquals(200, allowed.status.value)
        assertEquals(302 to "/new", redirection("/c/ref"))
    }

    @Test
    fun `7_1 the example of UPDATEREDIRECTREF`() = webDavTest {
        for ((lifetime, status) in listOf("temporary" to 302, "permanent" to 301)) {
            val path = "/$lifetime.ref"
            redirect(path, "/i-d/draft-webdav-protocol-08.txt", lifetime)
            val body = """<?xml version="1.0" encoding="utf-8" ?>
                <D:updateredirectref xmlns:D="DAV:">
                  <D:reftarget>
                    <D:href>/i-d/draft-webdav-protocol-08b.txt</D:href>
                  </D:reftarget>
                </D:updateredirectref>"""
            assertEquals(200, status(updating, path, toReference, body = body))
            assertEquals(status to "/i-d/draft-webdav-protocol-08b.txt", redirection(path))
        }
    }

    @Test
    fun `7 what the request does not mention stays the same`() = webDavTest {
        redirect("/ref", "/target")
        val steps = listOf(
            Triple(null, "permanent", 301 to "/target"),
            Triple("/new", null, 301 to "/new"),
            Triple(null, null, 301 to "/new"),
            Triple("/newer", "temporary", 302 to "/newer"),
        )
        for ((target, lifetime, expected) in steps) {
            assertEquals(200, changeRedirect(updating, "/ref", target, lifetime, toReference).status.value)
            assertEquals(expected, redirection("/ref"))
        }
    }

    @Test
    fun `7 must-be-redirectref`() = webDavTest {
        send("PUT", "/a", "x")
        send("PUT", "/empty")
        send("MKCOL", "/c/")
        for ((path, status) in listOf("/" to 403, "/a" to 403, "/empty" to 403, "/c/" to 403, "/missing" to 404)) {
            assertRefused(status, "must-be-redirectref", changeRedirect(updating, path, "/target", null, toReference))
        }
        assertEquals("x", text("/a"))
    }
}
