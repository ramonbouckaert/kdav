package io.bouckaert.kdav.protocol.sync

import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.webDavTest
import io.ktor.http.encodeURLPathPart
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** Follows random changes the way that a client does. */
class SyncClientTest {
    @Test
    fun `clients that apply the reports know what is there`() = (1..4).forEach { followChanges(Random(it)) }

    /** Makes random changes, with now and then a report that a pretend client applies to what it knows. */
    private fun followChanges(random: Random) = webDavTest {
        val names = listOf("a", "b", "c d", "é&?", "%41", "a.b", "a-", "A")
        fun randomPath(depth: Int) = (1..depth).joinToString("") { "/" + names.random(random).encodeURLPathPart() }
        suspend fun change() {
            val path = randomPath(random.nextInt(1, 4))
            val other = randomPath(random.nextInt(1, 4))
            when (random.nextInt(10)) {
                0, 1, 2 -> send("PUT", path, "x".repeat(random.nextInt(3)))
                3, 4 -> send("MKCOL", path)
                5 -> send("DELETE", path)
                6 -> transfer("MOVE", path, other)
                7 -> transfer("COPY", path, other)
                8 -> changeBinding("BIND", other.substringBeforeLast('/') + "/", "a", path)
                9 -> send("LOCK", path, lockInfo()).headers["Lock-Token"]?.let { unlock(path, it.trim('<', '>')) }
            }
        }

        val body = "<propfind xmlns='DAV:'><prop><getetag/></prop></propfind>"
        val known = sortedMapOf<String, String?>()
        var token = ""
        repeat(30) { round ->
            repeat(random.nextInt(8)) { change() }
            val limit = listOf(null, 1, 2, 5).random(random)
            do {
                val report = sync("/", token, "infinite", limit)
                for (href in report.hrefs) {
                    // Whatever has this name now replaces a file, and unless it is a collection, also one's members.
                    val name = href.trimEnd('/')
                    val isCollection = href.endsWith("/") && href !in report.removed
                    known.keys.removeIf { it == name || !isCollection && it.startsWith("$name/") }
                    if (href !in report.removed) known[href] = report.result.value(href, "getetag")
                }
                token = report.token
                if (report.isTruncated && random.nextInt(4) == 0) change()
            } while (report.isTruncated)
            val listing = propfind("/", "infinity", body)
            val actual = (listing.hrefs - "/").associateWith { listing.value(it, "getetag") }.toSortedMap()
            assertEquals(actual, known, "round $round")
        }
    }
}
