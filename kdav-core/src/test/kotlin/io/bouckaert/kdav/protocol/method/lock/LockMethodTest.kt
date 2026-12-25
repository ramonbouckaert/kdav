package io.bouckaert.kdav.protocol.method.lock

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** kdav's own choices in LOCK. RFC conformance is tested in `standards`. */
class LockMethodTest {
    @Test
    fun `locks last an hour by default and at most a week`() = webDavTest {
        send("PUT", "/a", "x")
        val week = 7 * 24 * 3600L
        val expected = mapOf(null to 3600L, "Infinite" to week, "Second-4100000000" to week, "Second-0" to 1L)
        for ((timeout, seconds) in expected) {
            val headers = listOfNotNull(timeout).map { "Timeout" to it }.toTypedArray()
            val lock = activeLocks(lock("/a", *headers)).single()
            assertTrue(lock.seconds in (seconds - 5)..seconds, "$timeout gave ${lock.seconds}")
            unlock("/a", lock.token)
        }
    }

    @Test
    fun `a new URL that ends in a slash cannot be locked`() = webDavTest {
        assertEquals(HttpStatusCode.Conflict, lock("/new/").status)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }
}
