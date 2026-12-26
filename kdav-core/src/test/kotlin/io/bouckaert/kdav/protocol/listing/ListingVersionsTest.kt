package io.bouckaert.kdav.protocol.listing

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ListingVersionsTest {
    private fun hashes(first: Long, count: Int) = LongArray(count) { first + it }

    @Test
    fun `the list that was not needed for the longest time is forgotten first`() {
        val versions = ListingVersions(capacity = 3 * 132)
        for ((number, version) in listOf("a", "b", "c").withIndex()) {
            versions.remember(version, hashes(number.toLong(), 100))
        }
        versions.remember("c", hashes(2, 100)) // which takes no more room than before
        assertContentEquals(hashes(0, 100), versions.find("a"))
        versions.remember("d", hashes(0, 100))
        assertNull(versions.find("b"))
        for (version in listOf("a", "c", "d")) assertNotNull(versions.find(version))
    }

    @Test
    fun `a list that is too large does not take the place of others`() {
        val versions = ListingVersions(capacity = 200)
        versions.remember("small", hashes(0, 10))
        versions.remember("large", hashes(0, 200))
        assertNotNull(versions.find("small"))
        assertNull(versions.find("large"))
    }
}
