package io.bouckaert.kdav.authentication

import java.time.Duration
import java.time.Instant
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
    fun `only so many nonces are remembered, but none that is forgotten can be used again`() {
        var now = Instant.parse("2026-01-01T00:00:00Z")
        val nonces = Nonces({ now }, capacity = 3)
        fun create() = nonces.create().also { now += Duration.ofMillis(1) }
        val unused = create()
        val first = create()
        assertTrue(nonces.use(first, 1))
        // More than the memory holds, each its own nonce, as a flood of logins would send.
        val others = List(3) { create() }
        for (nonce in others) assertTrue(nonces.use(nonce, 1))
        // Somebody may have overheard the request that the first was used for, and be waiting for this.
        assertFalse(nonces.use(first, 1), "a repeated count")
        assertFalse(nonces.use(first, 2), "a new count")
        assertFalse(nonces.use(unused, 1), "older than one that was forgotten")
        for (nonce in others) {
            assertFalse(nonces.use(nonce, 1), "still remembered")
            assertTrue(nonces.use(nonce, 2), "still valid")
        }
        assertTrue(nonces.use(create(), 1), "the new one that the client gets")
    }
}
