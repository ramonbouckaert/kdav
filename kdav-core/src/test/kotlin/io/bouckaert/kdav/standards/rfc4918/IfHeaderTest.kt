package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * A lock token that no lock has. It is the one from the examples in
 * [section 10.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4).
 */
private const val TOKEN = "<urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2>"

/**
 * The `If` header (RFC 4918 [section 10.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4)). It makes a
 * request depend on entity tags and lock tokens, and is also how a client shows that it knows about a lock.
 *
 * Those two purposes are separate, which is the hardest part to get right. Most tests use GET, where only the first one
 * matters, so that the status depends on nothing but the condition. In the names, a list is what is in a pair of round
 * brackets, and a tag is the URL in front of a list.
 */
class IfHeaderTest {
    /** The status of a request for [path] with this [condition] in its `If` header. */
    private suspend fun WebDavTestScope.conditional(path: String, condition: String, method: String = "GET") =
        send(method, path) { headers["If"] = condition }.status.value

    /** The entity tag of what is at [path], with its quotation marks. */
    private suspend fun WebDavTestScope.etag(path: String) = send("HEAD", path).headers["ETag"]!!

    /**
     * [Section 10.4.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.1):
     *
     * > If this header is evaluated and all state lists fail, then the request MUST fail with a 412 (Precondition
     * > Failed) status.
     *
     * The header demands an entity tag that the file does not have. It is not only for methods that change something,
     * and not only for those of WebDAV, so seven are tried on the file. MKCOL needs a URL where nothing exists, and
     * what does not exist has no entity tag either.
     *
     * Several of these requests have no body or no `Destination`, and would be refused for that reason too. The 412
     * shows that the condition comes first.
     */
    @Test
    fun `10_4_1 a false header fails every method and changes nothing`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in listOf("GET", "PUT", "DELETE", "PROPFIND", "PROPPATCH", "COPY", "MOVE")) {
            assertEquals(412, conditional("/a", """(["other"])""", method), method)
        }
        assertEquals(412, conditional("/new", """(["other"])""", "MKCOL"))
        assertEquals("x", text("/a"))
        assertFalse(isMapped("/new"))
    }

    /**
     * [Section 10.4.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.1):
     *
     * > the request can succeed only if one of the described state lists succeeds.
     *
     * The condition is the entity tag that the file has. This is how a client can say "replace it, but only if nobody
     * else has changed it since I read it". The tag is requested again before DELETE, because the PUT has changed it.
     */
    @Test
    fun `10_4_1 a true header lets the request proceed`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(204, conditional("/a", "([${etag("/a")}])", "PUT"))
        assertEquals(204, conditional("/a", "([${etag("/a")}])", "DELETE"))
    }

    /**
     * [Section 10.4.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.2):
     *
     * > If = "If" ":" ( 1\*No-tag-list | 1\*Tagged-list )
     *
     * [Section 10.4.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.2):
     *
     * > Note that the two list types cannot be mixed within an If header.
     *
     * Among the values are lists that are empty or not closed, a `Not` with nothing after it, an entity tag without its
     * brackets or its quotation marks, a tag without a list, a token without a list, and a mixture of both kinds.
     *
     * A header that the server cannot read is an error of the client, and is not the same as a condition that is false.
     * Above all it must not be ignored: the client has asked for protection, and would believe that it has it.
     */
    @Test
    fun `10_4_2 an invalid header is a bad request`() = webDavTest {
        send("PUT", "/a", "x")
        val invalid = listOf(
            "", "x", "()", "(", "(Not)", """("x")""", "([x])", "</a>", "</a> x", "(<>)",
            TOKEN, "($TOKEN) </a> ($TOKEN)", // tagged and untagged lists cannot be mixed
        )
        for (header in invalid) assertEquals(400, conditional("/a", header), header)
    }

    /**
     * [Section 10.4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.3):
     *
     * > The whole list evaluates to true if and only if each condition evaluates to true (that is, the list represents
     * > a logical conjunction of Conditions).
     *
     * [Section 10.4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.3):
     *
     * > if there's more than one List, that List sequence represents a logical disjunction of the Lists
     *
     * [Section 10.4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.3):
     *
     * > the "Not" applies only to the subsequent entity-tag or state-token
     *
     * This is a truth table made from an entity tag that matches and one that does not. Conditions in one list are
     * joined by "and", and lists by "or". `Not` reverses only the condition right after it. If it applied to each
     * condition in the list, `(Not no yes)` would be false, and if it applied to the list as a whole, `(Not yes no)`
     * would be true.
     *
     * The last two have tags. They name the file that is requested, so they must change nothing. The very last has one
     * tag for two lists: "A Resource-Tag applies to all subsequent Lists, up to the next Resource-Tag"
     * ([section 10.4.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.2)).
     */
    @Test
    fun `10_4_3 every condition in a list must hold but only one list`() = webDavTest {
        send("PUT", "/a", "x")
        val yes = "[${etag("/a")}]"
        val no = """["other"]"""
        val expected = mapOf(
            "($yes)" to 200,
            "($yes $yes)" to 200,
            "($yes $no)" to 412,
            "($no) ($yes)" to 200,
            "($no)($no)" to 412,
            "(Not $no)" to 200,
            "(Not $yes)" to 412,
            "(Not $no $yes)" to 200,
            "(Not $yes $yes)" to 412,
            "(Not $yes $no)" to 412, // Not applies only to the next condition
            "</a> ($no) </a> ($yes)" to 200,
            "</a> ($no) ($yes)" to 200,
        )
        for ((header, status) in expected) assertEquals(status, conditional("/a", header), header)
    }

    /**
     * [Section 10.4.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.4):
     *
     * > The resource is identified by the URI along with the token, in tagged list production, or by the Request-URI in
     * > untagged list production.
     *
     * `/a` is requested, but the condition is about `/b`. So it is true with the entity tag of `/b`, and false with
     * that of `/a`. The two files differ in size, so that their tags cannot be equal by accident.
     *
     * The tag can be a path or a complete URL. The last one has the right path on another host. The server knows
     * nothing about that resource, so the condition is false, as for a URL where nothing exists.
     */
    @Test
    fun `10_4_4 a tagged list applies to the resource it names`() = webDavTest {
        send("PUT", "/a", "x")
        send("PUT", "/b", "other content")
        val a = "[${etag("/a")}]"
        val b = "[${etag("/b")}]"
        assertEquals(200, conditional("/a", "</b> ($b)"))
        assertEquals(412, conditional("/a", "</b> ($a)"))
        assertEquals(200, conditional("/a", "<http://localhost/b> ($b)"))
        assertEquals(200, conditional("/a", "</a> ($a)"))
        assertEquals(412, conditional("/a", "<http://example.com/a> ($a)"))
    }

    /**
     * [Section 10.4.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.4):
     *
     * > A lock state token is considered to match if the resource is anywhere in the scope of the lock.
     *
     * The lock is on the collection and covers the file in it, although the file was never locked itself. The token
     * must match there, and not on a file outside. The same is tried with the URL in a tag instead of in the request,
     * and at the end with `Not`.
     */
    @Test
    fun `10_4_4 a lock token matches everything in the scope of its lock`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/a", "/b")) send("PUT", path, "x")
        val token = lockToken("/c")
        for ((path, status) in mapOf("/c/a" to 200, "/b" to 412)) {
            assertEquals(status, conditional(path, "(<$token>)"), path)
            assertEquals(status, conditional("/b", "<$path> (<$token>)"), path)
        }
        assertEquals(412, conditional("/c/a", "(Not <$token>)"))
    }

    /**
     * [Section 10.4.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.1):
     *
     * > a state token counts as being submitted independently of whether the server actually has evaluated the state
     * > list it appears in, and also independently of whether or not the condition it expressed was found to be true.
     *
     * Both headers are true as a whole because of `(Not <DAV:no-lock>)`, which is always true. In the first it comes
     * before the list with the token, so a server that stops at the first true list never looks at the token. In the
     * second, the list with the token is false. The PUT must succeed both times, because the client has shown that it
     * knows the token.
     *
     * At the end only the part that is always true is left. The condition holds, but no token was submitted, so the
     * lock refuses the PUT with 423. That is another answer than the 412 for a false condition.
     */
    @Test
    fun `10_4_1 a token is submitted even if its condition is false or not evaluated`() = webDavTest {
        send("PUT", "/a", "x")
        val token = lockToken("/a")
        for (condition in listOf("(Not <DAV:no-lock>) (<$token>)", "(Not <$token>) (Not <DAV:no-lock>)")) {
            assertEquals(204, conditional("/a", condition, "PUT"), condition)
        }
        assertEquals(423, conditional("/a", "(Not <DAV:no-lock>)", "PUT"))
    }

    /**
     * [Section 10.4.10](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.10):
     *
     * > the lock token must be compared to the identified resource, which is the 'specs' collection identified by the
     * > URL in the tagged list production. If the 'specs' collection is not locked by a lock with the specified lock
     * > token, the request MUST fail.
     *
     * This is the example of the RFC. A member is deleted, while the condition is about the locked collection. With a
     * token that the lock does not have, the answer is 412. With the right one, the condition is true and the token
     * counts as submitted, also for removing a member of the collection.
     */
    @Test
    fun `10_4_10 a token tagged with the locked collection`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val token = lockToken("/c")
        assertEquals(412, conditional("/c/a", "</c/> ($TOKEN)", "DELETE"))
        assertEquals(204, conditional("/c/a", "<http://localhost/c/> (<$token>)", "DELETE"))
    }

    /**
     * [Section 10.4.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.8):
     *
     * > "DAV:no-lock" is known to never represent a current lock token. ... Thus, by applying "Not" to a state token
     * > that is known not to be current, the Condition always evaluates to true.
     *
     * A client whose lock may have expired can add this, so that the request goes through anyway. Without it the token
     * that is no longer valid makes the request fail, and with it the request succeeds.
     */
    @Test
    fun `10_4_8 a condition that is always true`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(412, conditional("/a", "($TOKEN)"))
        assertEquals(200, conditional("/a", "($TOKEN) (Not <DAV:no-lock>)"))
    }

    /**
     * [Section 10.4.9](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.9):
     *
     * > either it must be locked with a lock token of "urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2" and have a weak
     * > entity tag W/"A weak ETag" or it must have a strong entity tag "strong ETag".
     *
     * This is the example of the RFC, with the real entity tag of the file in the second list. The first list is false,
     * for two reasons, and the second is true, so the copy is made. The second request has a wrong tag there, and must
     * fail.
     */
    @Test
    fun `10_4_9 a tagged list in COPY`() = webDavTest {
        send("PUT", "/a", "x")
        val copy = """</a> ($TOKEN [W/"A weak ETag"]) ([${etag("/a")}])"""
        assertEquals(201, transfer("COPY", "/a", "/b", "If" to copy).status.value)
        assertEquals(412, transfer("COPY", "/a", "/c", "If" to """</a> ($TOKEN) (["other"])""").status.value)
    }

    /**
     * [Section 10.4.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.4):
     *
     * > Handling unmapped URLs: For both ETags and state tokens, treat as if the URL identified a resource that exists
     * > but does not have the specified state.
     *
     * The collection is locked, but the URL in it leads to nothing yet. Nothing can be in the scope of a lock only if
     * it exists, so the condition with the token is false there, even though a file created at this URL would be locked
     * right away.
     *
     * With `Not` the condition is true. The token is submitted all the same, so the PUT may create the file in the
     * locked collection.
     */
    @Test
    fun `10_4_11 an unmapped URL has no lock token`() = webDavTest {
        send("MKCOL", "/c")
        val token = lockToken("/c")
        assertEquals(412, conditional("/c/none", "(<$token>)", "PUT"))
        assertEquals(201, conditional("/c/none", "(Not <$token>)", "PUT"))
    }

    /**
     * [Section 10.4.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.11):
     *
     * > If: `</specs/rfc2518.doc>` (\["4217"\]) will evaluate to false (the URI isn't mapped, thus the resource
     * > identified by the URI doesn't have an entity matching the ETag "4217").
     *
     * [Section 10.4.11](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.4.11):
     *
     * > If: `</specs/rfc2518.doc>` (Not \["4217"\]) will consequently evaluate to true.
     *
     * These are the two examples of the RFC. The URL without a resource is only in the tag, and the request itself is
     * for a file that exists. So the answer is 412 or 200, and never 404.
     */
    @Test
    fun `10_4_11 an unmapped URL has no entity tag`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(412, conditional("/a", """</none> (["4217"])"""))
        assertEquals(200, conditional("/a", """</none> (Not ["4217"])"""))
        val tooLong = "/" + "x".repeat(256)
        assertEquals(412, conditional("/a", """<$tooLong> (["4217"])"""))
        assertEquals(200, conditional("/a", """<$tooLong> (Not ["4217"])"""))
    }
}
