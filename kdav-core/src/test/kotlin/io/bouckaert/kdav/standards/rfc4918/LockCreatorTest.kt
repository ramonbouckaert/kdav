package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.User
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The header that makes a request come from alice, who takes out the locks. */
private val alice = "X-User" to "alice"
/** The header that makes a request come from bob, who knows the tokens but did not create the locks. */
private val bob = "X-User" to "bob"

/**
 * Who may use a lock (RFC 4918 [section 6.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.4)).
 *
 * A lock token is not a secret: everybody who can read the file finds it with PROPFIND. So knowing the token is not
 * enough. The user must also be the one who created the lock.
 */
class LockCreatorTest {
    /**
     * Runs [test] with a server that believes the `X-User` header, so that a test can be several users without
     * passwords. A request without the header comes from somebody who has not logged in.
     */
    private fun test(test: suspend WebDavTestScope.() -> Unit) =
        webDavTest(user = { call -> call.request.headers["X-User"]?.let { User(it) } }, test = test)

    /**
     * [Section 6.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.4):
     *
     * > When a locked resource is modified, a server MUST check that the authenticated principal matches the lock
     * > creator (in addition to checking for valid lock token submission).
     *
     * alice locks a collection. Then bob, and somebody who is not logged in, try to change it with alice's token, by
     * every method that a lock restricts. All must get 423, as if they had not sent the token at all. The file must be
     * unchanged. The same request by alice must succeed, which shows that the token and the header were right all
     * along.
     */
    @Test
    fun `6_4 only the creator of a lock can use it to change the resource`() = test {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "old")
        val token = lockToken("/c/", alice)
        val submitted = "If" to "</c/> (<$token>)"
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        for (user in listOf(bob, null)) {
            val headers = listOfNotNull(user, submitted).toTypedArray()
            assertEquals(423, status("PUT", "/c/a", *headers, body = "new"), "$user")
            assertEquals(423, status("PUT", "/c/new", *headers, body = "new"), "$user")
            assertEquals(423, status("POST", "/c/", *headers, body = "new"), "$user")
            assertEquals(423, status("MKCOL", "/c/new", *headers), "$user")
            assertEquals(423, status("PROPPATCH", "/c/a", *headers, body = patch), "$user")
            assertEquals(423, status("DELETE", "/c/a", *headers), "$user")
            assertEquals(423, status("MOVE", "/c/a", *headers, "Destination" to "/b"), "$user")
            assertEquals(423, status("COPY", "/c/a", *headers, "Destination" to "/c/b"), "$user")
        }
        assertEquals("old", text("/c/a"))
        assertEquals(204, status("PUT", "/c/a", alice, submitted, body = "new"))
    }

    /**
     * [Section 9.11.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.11.1):
     *
     * > 403 (Forbidden) - The currently authenticated principal does not have permission to remove the lock.
     *
     * [Section 6.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.4):
     *
     * > The server MAY allow privileged users other than the lock creator to destroy a lock (for example, the resource
     * > owner or an administrator).
     *
     * The status is 403 here and not 423: the lock is not in the way of the request but is what the request is about,
     * and a token would not help. kdav does not let other users remove a lock. If alice could not be reached, the lock
     * would still time out.
     *
     * A refresh by somebody else is refused for the same reason. Otherwise they could keep the file locked for alice's
     * client for as long as they like, or shorten the time.
     */
    @Test
    fun `6_4 only the creator of a lock can refresh or remove it`() = test {
        send("PUT", "/a", "x")
        val token = lockToken("/a", alice)
        for (user in listOf(arrayOf(bob), emptyArray())) {
            assertEquals(403, status("UNLOCK", "/a", *user, "Lock-Token" to "<$token>"))
            assertEquals(403, status("LOCK", "/a", *user, "If" to "(<$token>)", "Timeout" to "Second-60"))
        }
        assertEquals(listOf(token), activeLocks("/a").map { it.token })
        assertEquals(200, status("LOCK", "/a", alice, "If" to "(<$token>)"))
        assertEquals(204, status("UNLOCK", "/a", alice, "Lock-Token" to "<$token>"))
    }

    /**
     * [Section 6.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-6.2):
     *
     * > if five principals have taken out shared write locks on the same resource, there will be five locks and five
     * > lock tokens, one for each principal.
     *
     * Both users have a shared lock on the same file. bob may write to it, but only with his own token. With alice's,
     * the lock does not count as his, and the request is refused.
     */
    @Test
    fun `6_4 users of a shared lock each use their own`() = test {
        send("PUT", "/a", "x")
        suspend fun share(user: Pair<String, String>) =
            lock("/a", user, body = lockInfo("shared")).headers["Lock-Token"]!!.removeSurrounding("<", ">")
        val tokens = mapOf(alice to share(alice), bob to share(bob))
        assertEquals(423, status("PUT", "/a", bob, "If" to "(<${tokens[alice]}>)", body = "y"))
        assertEquals(204, status("PUT", "/a", bob, "If" to "(<${tokens[bob]}>)", body = "y"))
    }
}
