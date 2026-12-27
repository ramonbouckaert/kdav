package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * LOCK (RFC 4918 [section 9.10](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10)): creating a lock, refreshing
 * it, how far it reaches, and when it ends.
 *
 * What a lock prevents is in [WriteLockTest], who may use it in [LockCreatorTest], and how it is removed in
 * [UnlockTest].
 */
class LockTest {
    /**
     * [Section 9.10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.1):
     *
     * > MUST contain a body with the value of the DAV:lockdiscovery property in a prop XML element. This MUST contain
     * > the full information about the lock just granted
     *
     * [Section 9.10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.1):
     *
     * > MUST include the Lock-Token response header with the token associated with the new lock.
     *
     * The test goes through every part of the description: the token, which must be the same in the header and the
     * body, because some clients read one and some the other; the scope, type and depth that were requested; the owner;
     * the root; and the time that is left. At the end a PROPFIND must find the same lock.
     */
    @Test
    fun `9_10_1 the response describes the new lock`() = webDavTest {
        send("PUT", "/a", "x")
        val response = lock("/a", "Depth" to "0", body = lockInfo("exclusive", "<D:owner>Jane Smith</D:owner>"))
        assertEquals(HttpStatusCode.OK, response.status)
        val lock = activeLocks(response).single()
        assertEquals("<${lock.token}>", response.headers["Lock-Token"])
        assertEquals("exclusive", lock.scope)
        assertEquals("write", lock.type)
        assertEquals("0", lock.depth)
        assertEquals("Jane Smith", lock.owner?.textContent)
        assertEquals("/a", lock.root)
        assertTrue(lock.seconds > 0)
        assertEquals(lock.token, activeLocks("/a").single().token)
    }

    /**
     * [Section 9.10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.1):
     *
     * > LOCK method requests to create a new lock MUST have an XML request body.
     *
     * The bodies are not XML, not finished, not in the namespace `DAV:`, for another element, without a scope, without
     * a type, with a type that does not exist, and with two scopes that exclude each other. A server that filled in
     * what is missing might give the client a shared lock where it relies on an exclusive one. So every one of them
     * must get 400, and no lock may exist after them.
     */
    @Test
    fun `9_10_1 a new lock needs a valid body`() = webDavTest {
        send("PUT", "/a", "x")
        val scope = "<D:lockscope><D:exclusive/></D:lockscope>"
        val type = "<D:locktype><D:write/></D:locktype>"
        val invalid = listOf(
            "x", "<D:lockinfo xmlns:D='DAV:'>", "<lockinfo>$scope$type</lockinfo>",
            "<D:other xmlns:D='DAV:'>$scope$type</D:other>",
            "<D:lockinfo xmlns:D='DAV:'>$type</D:lockinfo>",
            "<D:lockinfo xmlns:D='DAV:'>$scope</D:lockinfo>",
            "<D:lockinfo xmlns:D='DAV:'>$scope<D:locktype><D:read/></D:locktype></D:lockinfo>",
            "<D:lockinfo xmlns:D='DAV:'><D:lockscope><D:exclusive/><D:shared/></D:lockscope>$type</D:lockinfo>",
        )
        for (body in invalid) assertEquals(HttpStatusCode.BadRequest, lock("/a", body = body).status, body)
        assertEquals(emptyList(), activeLocks("/a"))
    }

    /**
     * [Section 9.10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.1):
     *
     * > The server MUST preserve the information provided by the client in the 'owner' element in the LOCK request.
     *
     * [Section 14.17](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.17):
     *
     * > The value provided MUST be treated as a dead property in terms of XML Information Item preservation.
     *
     * The owner is free text by which people can find each other, like a name or an address. Here it has text and
     * elements mixed, an element and an attribute from a foreign namespace, and characters that are special in XML. The
     * language and a prefix are declared on the element around it. Everything must be both in the answer to LOCK and in
     * a PROPFIND after it.
     */
    @Test
    fun `9_10_1 and 14_17 the owner is preserved`() = webDavTest {
        send("PUT", "/a", "x")
        val content = "Jane <D:href>http://example.org/~jane</D:href><z:x z:y='1 &lt; 2'>é&amp;</z:x> end"
        val owner = "<D:owner>$content</D:owner>"
        val body = lockInfo("exclusive", owner).replace("<D:lockinfo ", "<D:lockinfo xmlns:z='urn:z' xml:lang='en' ")
        for (lock in activeLocks(lock("/a", body = body)) + activeLocks("/a")) {
            val stored = assertNotNull(lock.owner)
            assertEquals("Jane http://example.org/~janeé& end", stored.textContent)
            assertEquals("en", stored.getAttribute("xml:lang"))
            val extension = stored.getElementsByTagNameNS("urn:z", "x").item(0) as Element
            assertEquals("1 < 2", extension.getAttributeNS("urn:z", "y"))
        }
    }

    /**
     * [Section 9.10.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.2):
     *
     * > A lock is refreshed by sending a LOCK request to the URL of a resource within the scope of the lock. ... A
     * > server MUST ignore the Depth header on a LOCK refresh. ... If the resource has other (shared) locks, those
     * > locks are unaffected by a lock refresh.
     *
     * [Section 9.10.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.2):
     *
     * > The Lock-Token header is not returned in the response for a successful refresh LOCK request
     *
     * The collection has two shared locks, and only one of them is refreshed, with a longer time. The request goes to a
     * member and not to the root of the lock, which is allowed because the member is in its scope. It has a `Depth` of
     * 1, which would be an error for a new lock and has to be ignored here.
     *
     * Both locks must still be there, the first with the new time and the second with what is left of its old one. The
     * ranges allow for the time that the test takes.
     */
    @Test
    fun `9_10_2 and 7_7 refreshing restarts the timeout of one lock`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val token = lockToken("/c", "Timeout" to "Second-100", scope = "shared")
        val other = lockToken("/c", "Timeout" to "Second-100", scope = "shared")
        // On a member of the locked collection, with a Depth that would otherwise be invalid.
        val headers = arrayOf("If" to "(<$token>)", "Timeout" to "Second-500", "Depth" to "1")
        val response = lock("/c/a", *headers, body = null)
        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.headers["Lock-Token"])
        for (locks in listOf(activeLocks(response), activeLocks("/c"))) {
            val seconds = locks.associate { it.token to it.seconds }
            assertEquals(setOf(token, other), seconds.keys)
            assertTrue(seconds[token]!! in 400..500)
            assertTrue(seconds[other]!! in 1..100)
        }
    }

    /**
     * [Section 9.10.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.2):
     *
     * > it MUST specify which lock to refresh by using the 'If' header with a single lock token (only one lock may be
     * > refreshed at a time).
     *
     * The first request has no `If` header, and the second has two tokens in it. In neither case does the server know
     * which lock is meant, so both are bad requests.
     */
    @Test
    fun `9_10_2 a refresh names exactly one lock`() = webDavTest {
        send("PUT", "/a", "x")
        val one = lockToken("/a", scope = "shared")
        val two = lockToken("/a", scope = "shared")
        assertEquals(400, lock("/a", body = null).status.value)
        assertEquals(400, lock("/a", "If" to "(<$one> <$two>)", body = null).status.value)
    }

    /**
     * [Section 9.10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.6):
     *
     * > 412 (Precondition Failed), with 'lock-token-matches-request-uri' precondition code - The LOCK request was made
     * > with an If header, indicating that the client wishes to refresh the given lock. However, the Request-URI did
     * > not fall within the scope of the lock identified by the token.
     *
     * One token belongs to a lock on another file, and the other to no lock at all. Each is sent twice. In the first
     * form, the `If` header is false by itself. In the second it is true, because of a condition that always is, and
     * yet there is nothing to refresh. The answer must be the same, with the condition code. Clients use it to find out
     * that they have lost their lock, for example after the computer was asleep.
     */
    @Test
    fun `9_10_6 a refresh outside the scope of the lock fails`() = webDavTest {
        for (path in listOf("/a", "/b")) send("PUT", path, "x")
        val token = lockToken("/a")
        for ((path, submitted) in listOf("/b" to token, "/a" to "urn:uuid:181d4fae-7d8c-11d0-a765-00a0c91e6bf2")) {
            // The second form makes the header true, so only the scope of the lock is wrong.
            for (condition in listOf("(<$submitted>)", "(<$submitted>) (Not <DAV:no-lock>)")) {
                val response = lock(path, "If" to condition, body = null)
                assertEquals(HttpStatusCode.PreconditionFailed, response.status, "$path $condition")
                assertEquals("lock-token-matches-request-uri" to emptyList(), error(response))
            }
        }
    }

    /**
     * [Section 9.10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.3):
     *
     * > Values other than 0 or infinity MUST NOT be used with the Depth header on a LOCK method.
     *
     * [Section 9.10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.3):
     *
     * > If no Depth header is submitted on a LOCK request, then the request MUST act as if a "Depth:infinity" had been
     * > submitted.
     *
     * For each allowed value the test looks at two things: the depth in the description of the lock, and whether a
     * member of the collection is locked. A lock could be described correctly without having the right effect. The
     * values 1 and `x` get 400.
     */
    @Test
    fun `9_10_3 Depth is 0 or infinity and defaults to infinity`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val expected = listOf(null to "infinity", "infinity" to "infinity", "0" to "0")
        for ((header, depth) in expected) {
            val headers = listOfNotNull(header).map { "Depth" to it }.toTypedArray()
            val token = lockToken("/c", *headers)
            assertEquals(depth, activeLocks("/c").single().depth)
            assertEquals(if (depth == "0") 0 else 1, activeLocks("/c/a").size, "$header")
            assertEquals(204, unlock("/c", token).status.value)
        }
        for (depth in listOf("1", "x")) assertEquals(400, lock("/c", "Depth" to depth).status.value, depth)
    }

    /**
     * [Section 9.10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.3):
     *
     * > partial success is not an option for LOCK or UNLOCK. Either the entire hierarchy is locked or no resources are
     * > locked.
     *
     * [Section 9.10.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.3):
     *
     * > the server MUST return a Multi-Status response with a 'response' element for at least one resource that
     * > prevented the lock from being granted ... Additionally, if the resource causing the failure was not the
     * > resource requested, then the server SHOULD include a 'response' element for the Request-URI as well, with a
     * > 'status' element containing 424 Failed Dependency.
     *
     * A file two levels down is locked, so its collection cannot be locked with everything in it. The answer has the
     * file with 423 and the collection with 424, but no token. The collection must not be locked, not even in part. A
     * lock with a depth of 0 does not include the file, so it must be possible afterwards.
     *
     * [section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4) asks for a plain 423 in this case, which
     * contradicts this section. kdav follows this one, because it is more specific and has an example.
     */
    @Test
    fun `9_10_3 a locked member prevents a Depth infinity lock and nothing is locked`() = webDavTest {
        send("MKCOL", "/c")
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/a", "x")
        lockToken("/c/d/a")
        val response = lock("/c")
        assertNull(response.headers["Lock-Token"])
        val result = multiStatus(response)
        assertEquals(setOf("/c/d/a", "/c/"), result.hrefs.toSet())
        assertEquals("HTTP/1.1 423 Locked", result.status("/c/d/a"))
        assertEquals("HTTP/1.1 424 Failed Dependency", result.status("/c/"))
        assertEquals(emptyList(), activeLocks("/c"))
        assertEquals(200, lock("/c", "Depth" to "0").status.value)
    }

    /**
     * [Section 7.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.4):
     *
     * > the request MUST fail with a 423 (Locked) status code, and the response SHOULD contain the
     * > 'no-conflicting-lock' precondition.
     *
     * The answer is a 207, as the test above explains. This one makes sure that the precondition is in it as well, with
     * the URL of the locked file, so a client can tell its user which file is in the way.
     */
    @Test
    fun `7_4 a refused Depth infinity lock reports the conflicting lock`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        lockToken("/c/a")
        assertContains(lock("/c").bodyAsText(), "<D:no-conflicting-lock><D:href>/c/a</D:href></D:no-conflicting-lock>")
    }

    /**
     * [Section 9.10.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.4):
     *
     * > A successful LOCK method MUST result in the creation of an empty resource that is locked (and that is not a
     * > collection) when a resource did not previously exist at that URL. Later on, the lock may go away but the empty
     * > resource remains.
     *
     * [Section 9.10.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.4):
     *
     * > A server MUST respond successfully to a GET request to an empty resource, either by using a 204 No Content
     * > response, or by using 200 OK with a Content-Length header indicating zero length
     *
     * This lets a client reserve a name before it uploads anything. The status is 201 and not 200, because something
     * was created. The file must be empty, can be read, and is in the listing of the collection. All of this is checked
     * twice, before and after the lock is removed: the file must not disappear with it.
     */
    @Test
    fun `9_10_4 and 7_3 locking an unmapped URL creates an empty resource that stays`() = webDavTest {
        val response = lock("/new")
        assertEquals(HttpStatusCode.Created, response.status)
        val token = activeLocks(response).single().token
        repeat(2) { attempt ->
            val content = send("GET", "/new")
            assertEquals(HttpStatusCode.OK, content.status)
            assertEquals("0", content.headers["Content-Length"])
            assertEquals(0, content.bodyAsBytes().size)
            assertContains(propfind("/", "1").hrefs, "/new")
            if (attempt == 0) assertEquals(204, unlock("/new", token).status.value)
        }
        assertEquals(emptyList(), activeLocks("/new"))
    }

    /**
     * [Section 7.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.3):
     *
     * > Can be updated (have content added) with a PUT request.
     *
     * [Section 7.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-7.3):
     *
     * > MUST NOT be converted into a collection. The server MUST fail a MKCOL request
     *
     * RFC 2518 had special "lock-null" resources, which could become a file or a collection. Here it is an ordinary
     * file, so MKCOL gets the 405 that it always gets for a file. The PUT gives it content, and the lock must survive
     * this.
     */
    @Test
    fun `7_3 a locked empty resource can be given content but not made a collection`() = webDavTest {
        val token = lockToken("/new")
        val submitted = "If" to "(<$token>)"
        assertEquals(405, status("MKCOL", "/new", submitted))
        assertEquals(204, status("PUT", "/new", submitted, body = "content"))
        assertEquals("content", text("/new"))
        assertEquals(token, activeLocks("/new").single().token)
    }

    /**
     * [Section 9.10.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.5):
     *
     * > if a shared lock is held on a resource, and an exclusive lock is requested, the table entry is "false",
     * > indicating that the lock must not be granted.
     *
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.1):
     *
     * > An exclusive lock (Section 6.2) conflicts with any other kind of lock on the same resource, whether either lock
     * > is direct or indirect.
     *
     * This is the table of section 9.10.5, with a lock that exists and one that is requested. Only two shared locks are
     * compatible. The whole table is tried twice: with the first lock directly on the file, and with one on its
     * collection that covers the file.
     *
     * Each refusal must have the condition `no-conflicting-lock` with the root of the lock that is in the way. That can
     * be the collection, although the request was for the file. The first lock must always survive.
     */
    @Test
    fun `9_10_5 lock compatibility`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        val expected = mapOf(
            ("shared" to "shared") to 200,
            ("shared" to "exclusive") to 423,
            ("exclusive" to "shared") to 423,
            ("exclusive" to "exclusive") to 423,
        )
        // Locking the file directly, then indirectly through its collection.
        for (root in listOf("/c/a", "/c")) {
            for ((scopes, status) in expected) {
                val token = lockToken(root, scope = scopes.first)
                val response = lock("/c/a", body = lockInfo(scopes.second))
                assertEquals(status, response.status.value, "$root $scopes")
                if (status == 423) {
                    assertEquals("no-conflicting-lock" to listOf(if (root == "/c") "/c/" else root), error(response))
                } else {
                    unlock("/c/a", activeLocks(response).first { it.token != token }.token)
                }
                assertEquals(token, activeLocks("/c/a").single().token)
                unlock(root, token)
            }
        }
    }

    /**
     * [Section 9.10.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.6):
     *
     * > 409 (Conflict) - A resource cannot be created at the destination until one or more intermediate collections
     * > have been created. The server MUST NOT create those intermediate collections automatically.
     *
     * A LOCK of a URL where nothing exists creates a file, so the same rule applies as for PUT.
     */
    @Test
    fun `9_10_6 a missing parent is a conflict`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, lock("/missing/a").status)
        assertFalse(isMapped("/missing"))
    }

    /**
     * [Section 6.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.5):
     *
     * > Lock token URIs MUST be unique across all resources for all time.
     *
     * [Section 6.5](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.5):
     *
     * > This specification encourages servers to create Universally Unique Identifiers (UUIDs) for lock tokens, and to
     * > use the URI form
     *
     * Twenty shared locks on one file must have twenty different tokens, all in the recommended form `urn:uuid:`. Of
     * course twenty tokens don't show that they are unique for all time, but that they are random UUIDs, which are made
     * for this purpose.
     */
    @Test
    fun `6_5 every lock token is unique and a URI`() = webDavTest {
        send("PUT", "/a", "x")
        val tokens = List(20) { lockToken("/a", scope = "shared") }
        assertEquals(tokens.size, tokens.toSet().size)
        assertEquals(tokens, activeLocks("/a").map { it.token })
        val uuid = Regex("urn:uuid:[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        for (token in tokens) assertTrue(token.matches(uuid), token)
    }

    /**
     * [Section 10.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.7):
     *
     * > TimeOut = "Timeout" ":" 1#TimeType TimeType = ("Second-" DAVTimeOutVal | "Infinite")
     *
     * [Section 10.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.7):
     *
     * > The timeout value for TimeType "Second" MUST NOT be greater than 2^32-1.
     *
     * [Section 6.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.6):
     *
     * > The lifetime is suggested by the client when creating or refreshing the lock, but the server ultimately chooses
     * > the timeout value.
     *
     * The header is a list from which the server takes the first value that it can use. The test has one value, one in
     * small letters, one after a word that means nothing, two in order of preference, the example of
     * [section 9.10.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.10.7), a number that is too big for any
     * type of integer, and nothing usable at all.
     *
     * A time that the server supports is used as it is. For the rest any valid time will do, since the server may
     * choose. What it must not do is fail, or answer with a time that is out of range.
     */
    @Test
    fun `10_7 the Timeout header`() = webDavTest {
        send("PUT", "/a", "x")
        val expected = mapOf(
            "Second-100" to 90..100L,
            "second-100" to 90..100L,
            "Extend, Second-100" to 90..100L,
            "Second-200, Second-100" to 190..200L,
            "Infinite, Second-4100000000" to 1..4294967295L,
            "Second-99999999999999999999" to 1..4294967295L,
            "nonsense" to 1..4294967295L,
        )
        for ((header, range) in expected) {
            val lock = activeLocks(lock("/a", "Timeout" to header)).single()
            assertTrue(lock.seconds in range, "$header gave ${lock.seconds}")
            unlock("/a", lock.token)
        }
    }

    /**
     * [Section 6.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.6):
     *
     * > If the timeout expires, then the lock SHOULD be removed. In this case the server SHOULD act as if an UNLOCK
     * > method was executed by the server on the resource using the lock token of the timed-out lock
     *
     * The lock lasts one second. It works at first, which the 423 shows. After the time is up it must be gone in every
     * way: from PROPFIND, for the `If` header, for others who want to write to the file, and for UNLOCK. The file that
     * LOCK has created stays.
     */
    @Test
    fun `6_6 a lock goes away when it times out`() = webDavTest {
        val token = lockToken("/a", "Timeout" to "Second-1")
        assertEquals(423, status("PUT", "/a", body = "x"))
        delay(1100)
        assertEquals(emptyList(), activeLocks("/a"))
        assertEquals(412, status("PUT", "/a", "If" to "(<$token>)", body = "x"))
        assertEquals(204, status("PUT", "/a", body = "x"))
        assertEquals(409, unlock("/a", token).status.value)
    }

    /**
     * [Section 6.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.6):
     *
     * > The timeout counter MUST be restarted if a refresh lock request is successful (see Section 9.10.2). The timeout
     * > counter SHOULD NOT be restarted at any other time.
     *
     * After more than a second, the owner of the lock reads and changes the file, with the token of the lock. The time
     * that is left must still be less than at the start. Otherwise a program that keeps saving would keep a lock
     * without knowing it.
     */
    @Test
    fun `6_6 only a refresh restarts the timeout`() = webDavTest {
        val submitted = "If" to "(<${lockToken("/a", "Timeout" to "Second-100")}>)"
        delay(1100)
        assertEquals(204, status("PUT", "/a", submitted, body = "x"))
        assertEquals(200, status("GET", "/a", submitted))
        assertEquals(207, status("PROPFIND", "/a", submitted))
        assertTrue(activeLocks("/a").single().seconds in 1..99)
        assertEquals(200, lock("/a", submitted, "Timeout" to "Second-100", body = null).status.value)
        assertTrue(activeLocks("/a").single().seconds >= 99)
    }
}
