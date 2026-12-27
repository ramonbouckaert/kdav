package io.bouckaert.kdav.fuse.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChallengeTest {
    @Test
    fun `one header can offer several ways`() {
        val (digest, basic, other) = Challenge.parse(
            listOf("""Digest realm="a, b=c", nonce = "x", algorithm=SHA-256, Basic REALM="d"""", "Negotiate"),
        )
        assertTrue(digest.isFor("digest"))
        assertEquals("a, b=c", digest["realm"])
        assertEquals("x", digest["nonce"])
        assertEquals("SHA-256", digest["algorithm"])
        assertTrue(basic.isFor("Basic"))
        assertEquals("d", basic["realm"])
        assertNull(basic["nonce"])
        assertTrue(other.isFor("Negotiate"))
    }

    @Test
    fun `quotes can be inside a value`() =
        assertEquals("""a "b" \""", Challenge.parse(listOf("""Basic realm="a \"b\" \\"""")).single()["realm"])

    @Test
    fun `nonsense offers nothing`() = assertEquals(emptyList(), Challenge.parse(listOf("realm=\"a\"", "")))
}
