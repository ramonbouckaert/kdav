package io.bouckaert.kdav.authentication

import java.time.InstantSource
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The server's part in Digest, which must not let logins fill up its memory. */
class NoncesTest {
    private val nonces = Nonces(InstantSource.system(), capacity = 3)

    @Test
    fun `a nonce cannot be used with the same count twice`() {
        val nonce = nonces.create()
        assertTrue(nonces.use(nonce, 1), "first use")
        assertFalse(nonces.use(nonce, 1), "a repeated count") // somebody may be repeating an overheard request
        assertTrue(nonces.use(nonce, 2), "a new count")
    }

    @Test
    fun `only so many nonces are remembered, so logins cannot fill up the memory`() {
        val first = nonces.create()
        assertTrue(nonces.use(first, 1))
        assertFalse(nonces.use(first, 1), "while it is remembered, a repeat is caught")
        // More than the memory holds, each its own nonce, as a flood of logins would send.
        repeat(3) { assertTrue(nonces.use(nonces.create(), 1)) }
        // The first is forgotten now, so its count can be used again, as if the nonce were too old.
        assertTrue(nonces.use(first, 1), "the oldest nonce was forgotten")
    }
}
