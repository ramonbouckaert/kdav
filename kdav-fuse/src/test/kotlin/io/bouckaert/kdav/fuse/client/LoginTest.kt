package io.bouckaert.kdav.fuse.client

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Which login is used for which challenge is in the tests of RFC 7616 and 7617. */
class LoginTest {
    private val login = Login("alice", "secret", isSecure = true)

    @Test
    fun `nothing is sent before the server says what it wants`() = assertNull(login.authorize("GET", "/"))

    @Test
    fun `what is not known or not complete is not tried`() {
        for (challenge in listOf(
            "Negotiate", "Digest realm=\"kdav\", qop=\"auth\"", "Digest nonce=\"a\", qop=\"auth\"",
            "Digest realm=\"kdav\", nonce=\"a\"",
        )) {
            assertFalse(login.learn(Challenge.parse(listOf(challenge)), hadLogin = false), challenge)
        }
        assertNull(login.authorize("GET", "/"))
    }
}
