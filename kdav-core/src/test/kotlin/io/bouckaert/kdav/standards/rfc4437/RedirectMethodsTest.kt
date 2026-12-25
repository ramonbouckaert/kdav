package io.bouckaert.kdav.standards.rfc4437

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * MKREDIRECTREF ([section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6)) and UPDATEREDIRECTREF
 * ([section 7](https://www.rfc-editor.org/rfc/rfc4437.html#section-7)) of RFC 4437, which create a redirect reference
 * and change it.
 *
 * A redirect reference is a resource that sends every client on to another URL. How it does this is in [RedirectTest].
 */
class RedirectMethodsTest {
    /**
     * The header that makes a request apply to the reference itself, instead of being redirected
     * ([section 12.2](https://www.rfc-editor.org/rfc/rfc4437.html#section-12.2)).
     */
    private val toReference = "Apply-To-Redirect-Ref" to "T"
    /** The method that creates a redirect reference. */
    private val creating = "MKREDIRECTREF"
    /** The method that changes a redirect reference. */
    private val updating = "UPDATEREDIRECTREF"

    /**
     * Checks that the request was refused with this [status] and this [condition] only.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4437.html#section-3):
     *
     * > Servers MUST report pre-/postcondition failures as described in Section 1.6 of this document.
     */
    private suspend fun WebDavTestScope.assertRefused(status: Int, condition: String, response: HttpResponse) {
        assertEquals(status, response.status.value, condition)
        assertEquals(setOf(condition), conditions(response))
    }

    /**
     * The status and `Redirect-Ref` header that a GET receives. The header has the target exactly as it was given
     * ([section 12.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-12.1)).
     */
    private suspend fun WebDavTestScope.redirection(path: String) =
        send("GET", path).let { it.status.value to it.headers["Redirect-Ref"] }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-6.1):
     *
     * > This request resulted in the creation of a new redirect reference resource at
     * > http://www.example.com/~whitehead/dav/spec08.ref, which points to the resource identified by the DAV:reftarget
     * > property.
     *
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-6.1):
     *
     * > The redirect reference resource's DAV:resourcetype property is set to DAV:redirectref, and its
     * > DAV:redirect-lifetime property has the value DAV:temporary.
     *
     * The request is the one from the RFC, and the server is mounted so that its URL fits. All that the RFC says about
     * the result is checked: the status, the target that a GET is sent to, the type and the lifetime. The target is
     * outside of the part of the server that kdav is responsible for, which is allowed.
     */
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

    /**
     * [Section 13.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-13.1):
     *
     * > It can be either DAV:permanent (HTTP status 301) or DAV:temporary (HTTP status 302).
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > If no DAV:redirect-lifetime element is specified, the server MUST behave as if a value of DAV:temporary was
     * > specified.
     *
     * The difference matters to clients: they may remember a permanent redirect, and then never ask for the old URL
     * again.
     */
    @Test
    fun `6 and 13_1 the lifetime decides the status`() = webDavTest {
        for ((lifetime, status) in mapOf(null to 302, "temporary" to 302, "permanent" to 301)) {
            redirect("/$lifetime", "/target", lifetime)
            assertEquals(status to "/target", redirection("/$lifetime"))
        }
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > The request body MUST be a DAV:mkredirectref XML element.
     *
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4437.html#section-7):
     *
     * > The request body MUST be a DAV:updateredirectref XML element.
     *
     * For both methods the test tries no body, no XML, the right element without its namespace, another element, a
     * target without a URL and one with two, and a lifetime that is empty or says both. MKREDIRECTREF also needs a
     * target, while UPDATEREDIRECTREF can do without. After all of this the new reference must not exist, and the old
     * one must be unchanged.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > (DAV:resource-must-be-null): A resource MUST NOT exist at the Request-URI.
     *
     * Something is there already: the root, a file, a collection with and without a slash, and another reference. The
     * last needs the header, since the request would be redirected without it. The file and the reference must still be
     * as they were. The status is 409 and not 403, because the client can remove the conflict and try again
     * ([RFC 3253 section 1.6](https://www.rfc-editor.org/rfc/rfc3253.html#section-1.6)).
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > (DAV:parent-resource-must-be-non-null): The Request-URI minus the last past segment MUST identify a collection.
     *
     * The parent does not exist in the first request, and is a file in the second. The status is 409, as for MKCOL.
     */
    @Test
    fun `6 parent-resource-must-be-non-null`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/missing/ref", "/a/ref")) {
            assertRefused(409, "parent-resource-must-be-non-null", changeRedirect(creating, path, "/target"))
        }
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > (DAV:name-allowed): The last segment of the Request-URI is available for use as a resource name.
     *
     * File names on Linux can have 255 bytes, and this one has 256.
     */
    @Test
    fun `6 name-allowed`() = webDavTest {
        assertRefused(403, "name-allowed", changeRedirect(creating, "/" + "x".repeat(256), "/target"))
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > (DAV:redirect-lifetime-supported): If the request body contains a DAV:redirect-lifetime element, the server
     * > MUST support the specified lifetime.
     *
     * `eternal` does not exist. It is not a mistake in the request, because "future protocols may define additional
     * values" ([section 13.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-13.1)), so it gets this condition
     * code and not a plain 400.
     */
    @Test
    fun `6 and 7 redirect-lifetime-supported`() = webDavTest {
        redirect("/ref", "/target")
        val condition = "redirect-lifetime-supported"
        assertRefused(403, condition, changeRedirect(creating, "/new", "/x", "eternal"))
        assertRefused(403, condition, changeRedirect(updating, "/ref", "/x", "eternal", toReference))
        assertEquals(404, send("GET", "/new").status.value)
        assertEquals(302 to "/target", redirection("/ref"))
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > (DAV:legal-reftarget): The specified is a legal URI or relative-ref.
     *
     * Each value breaks the syntax of RFC 3986 in another way: characters that must be escaped, broken escapes, a
     * scheme that is not valid, brackets in the wrong place or without an IP address, a port that is not a number, or
     * two fragments. The last one would matter for security as well. It has a line break and what looks like another
     * header. If it got into `Location`, an attacker could add headers to the answers that others receive.
     */
    @Test
    fun `6 and 7 legal-reftarget`() = webDavTest {
        redirect("/ref", "/target")
        val illegal = listOf(
            "a b", "%zz", "/%4", "é", "1a:b", "a_b:c", ":a", "http://a b/", "http://[::1/", "http://a:b/",
            "http://a@b@c/", "http://[zz]/", "/a[b]", "/a\\b", "a#b#c", "/a|b", "/a^b", "/a`b", "/a{b}", "&quot;",
            "&lt;a&gt;", "/a&#10;b", "/a&#13;&#10;X: y",
        )
        for (target in illegal) {
            assertRefused(403, "legal-reftarget", changeRedirect(creating, "/new", target))
            assertRefused(403, "legal-reftarget", changeRedirect(updating, "/ref", target, null, toReference))
        }
        assertEquals(404, send("GET", "/new").status.value)
        assertEquals(302 to "/target", redirection("/ref"))
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4437.html#section-3):
     *
     * > A target resource can be anything that can be identified by an absolute URI
     *
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > MUST contain either a URI or a relative-ref (see \[RFC3986\], Sections 3 and 4.2).
     *
     * These are legal, however unusual they look: other schemes such as `mailto`, `tel` and `ldap`, addresses with a
     * user or an IPv6 address, all kinds of relative references, even the empty one, and every character that RFC 3986
     * allows. `Redirect-Ref` must return each exactly as it was given.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4437.html#section-6):
     *
     * > (DAV:locked-update-allowed): If the collection identified by the Request-URI minus the last path segment is
     * > write-locked, then the appropriate token MUST be specified in an If request header.
     *
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4437.html#section-7):
     *
     * > (DAV:locked-update-allowed): if the resource is write-locked, then the appropriate token MUST be specified in
     * > an If request header.
     *
     * The new reference is refused in a locked collection, whatever the depth of the lock, and accepted with the token.
     * Then the reference itself is locked and changed in the same way. The answer has two condition codes: this one,
     * and `lock-token-submitted`, which RFC 4918
     * ([RFC 4918 section 16](https://www.rfc-editor.org/rfc/rfc4918.html#section-16)) has for all methods.
     */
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

    /**
     * [Section 7.1](https://www.rfc-editor.org/rfc/rfc4437.html#section-7.1):
     *
     * > This request has updated the redirect reference's DAV:reftarget property to
     * > "/i-d/draft-webdav-protocol-08b.txt" and has not changed the DAV:redirect-lifetime value.
     *
     * It is sent to a temporary and to a permanent reference, because only with both can one see that the lifetime
     * stays the same.
     */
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

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4437.html#section-7):
     *
     * > If no DAV:reftarget element is specified, the server MUST NOT change the target of the redirect reference.
     *
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4437.html#section-7):
     *
     * > If no DAV:redirect-lifetime element is specified, the server MUST NOT change the lifetime of the redirect
     * > reference.
     *
     * Four requests follow each other: only the lifetime, only the target, nothing at all, and both.
     */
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

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc4437.html#section-7):
     *
     * > (DAV:must-be-redirectref): the resource identified by the Request-URI must be a redirect reference resource as
     * > defined by this specification.
     *
     * This is tried on the root, a file, a collection, and an empty file, because kdav stores a reference as an empty
     * file with an attribute. Where nothing exists, the status is 404 and the condition code is the same.
     */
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
