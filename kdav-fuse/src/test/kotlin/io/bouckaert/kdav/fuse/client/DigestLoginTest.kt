package io.bouckaert.kdav.fuse.client

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

/** What a good server sends, and the right answer to that, is in the tests of RFC 7616. */
class DigestLoginTest {
    @Test
    fun `a server that forgets something gets an answer nevertheless`() {
        val challenge = Challenge.parse(listOf("Digest")).single()
        val answer = DigestLogin("alice", "secret", DigestAlgorithm.Md5, challenge).authorize("GET", "/")
        assertContains(answer, "realm=\"\", nonce=\"\"")
        assertFalse("opaque" in answer)
    }
}
