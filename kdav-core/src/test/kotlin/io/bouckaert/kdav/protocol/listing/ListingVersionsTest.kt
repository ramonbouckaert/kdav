package io.bouckaert.kdav.protocol.listing

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ListingVersionsTest {
    private fun rows(name: String, count: Int) = ListingRows(List(count) { "$name$it" })

    @Test
    fun `the list that was not needed for the longest time is forgotten first`() {
        val versions = ListingVersions(capacity = 3 * 132)
        val (a, b, c, d) = listOf("a", "b", "c", "d").map { rows(it, 100) }
        for (rows in listOf(a, b, c)) versions.remember(rows)
        versions.remember(c) // which takes no more room than before
        assertContentEquals(a.hashes, versions.find(a.version))
        versions.remember(d)
        assertNull(versions.find(b.version))
        for (rows in listOf(a, c, d)) assertNotNull(versions.find(rows.version))
    }

    @Test
    fun `a list that is too large does not take the place of others`() {
        val versions = ListingVersions(capacity = 200)
        val (small, large) = rows("a", 10) to rows("b", 200)
        for (rows in listOf(small, large)) versions.remember(rows)
        assertNotNull(versions.find(small.version))
        assertNull(versions.find(large.version))
    }
}
