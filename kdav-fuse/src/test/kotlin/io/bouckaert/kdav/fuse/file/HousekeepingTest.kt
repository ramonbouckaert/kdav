package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.TestServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val MIB = 1L shl 20

class HousekeepingTest {
    private val server = TestServer()
    private val client = server.client()
    private val blocks = Blocks()
    private val files = RemoteFiles(client, blocks = blocks)
    private var used = 20 * MIB
    private var needed = 7 * MIB
    private var collections = 0
    private val housekeeping = Housekeeping(files, { used }) {
        collections++
        used = needed
    }

    @AfterTest
    fun cleanUp() {
        files.close()
        client.close()
        server.close()
    }

    private fun assertCollects(isExpected: Boolean) {
        val before = collections
        housekeeping.run()
        assertEquals(if (isExpected) 1 else 0, collections - before)
    }

    @Test
    fun `nothing is collected if there is little to give back`() {
        assertCollects(true)
        assertCollects(true)
        assertCollects(false)
        used += 3 * MIB
        assertCollects(false)
        used += MIB
        assertCollects(true)
    }

    /** Then no more memory is in use than after the last collection, so that does not say that there is a reason. */
    @Test
    fun `what was still needed the last time is given back too`() {
        needed = 30 * MIB
        used = 40 * MIB
        assertCollects(true)
        needed = 7 * MIB
        assertCollects(true)
        assertEquals(7 * MIB, used)
        assertCollects(false)
    }

    /** They are outside the heap, so that does not become larger. But only a collection gives them back. */
    @Test
    fun `blocks that nobody needs are a reason to collect`() {
        repeat(2) { assertCollects(true) }
        blocks.giveBack(assertNotNull(blocks.take()))
        assertCollects(false)
        repeat(2) { assertCollects(true) }
        assertCollects(false)
    }
}
