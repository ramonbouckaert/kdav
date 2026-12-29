package io.bouckaert.kdav.storage.metadata.snapshot

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SnapshotNamesTest {
    private val names = SnapshotNames("kdav-")

    /** Others are not deleted when they are old. */
    @Test
    fun `only names that kdav gives are known`() {
        val time = "20261225T103107.123456Z"
        val name = names.at(Instant.parse("2026-12-25T10:31:07.123456Z"))
        assertEquals("kdav-$time", name.label)
        assertEquals(name.made, names.parse(name.label)?.made)
        for (other in listOf(time, "other-$time", "my-kdav-$time", "kdav-", "kdav-2026", "kdav-$time-")) {
            assertNull(names.parse(other), other)
        }
    }
}
