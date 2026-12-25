package io.bouckaert.kdav.standards.rfc6578

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.webDavTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

class ReportedChangeTest {
    /** The members of `/c/` that are reported as changed and as removed after [change]. */
    private suspend fun WebDavTestScope.changes(
        level: String = "1",
        change: suspend WebDavTestScope.() -> Unit,
    ): Pair<List<String>, List<String>> {
        val token = sync("/c/", level = level).token
        change()
        val report = sync("/c/", token, level)
        assertEquals(report.hrefs.size, report.changed.size + report.removed.size)
        return report.changed.map { it.removePrefix("/c/") } to report.removed.map { it.removePrefix("/c/") }
    }

    private fun changeTest(test: suspend WebDavTestScope.() -> Unit) = webDavTest {
        for (path in listOf("/c", "/c/d", "/other")) send("MKCOL", path)
        for (path in listOf("/c/a", "/c/b", "/c/d/e", "/other/x")) send("PUT", path, "x")
        test()
    }

    @Test
    fun `3_4 an empty token gives every member of any type, and nothing that was removed`() = changeTest {
        redirect("/c/r", "/other/")
        send("DELETE", "/c/b")
        val report = sync("/c/")
        assertEquals(listOf("/c/a", "/c/d/", "/c/r"), report.changed)
        assertEquals(emptyList(), report.removed)
        send("MKCOL", "/empty")
        assertEquals(emptyList(), sync("/empty/").hrefs)
    }

    @Test
    fun `3_5_1 members that are newly mapped`() = changeTest {
        val reported = changes {
            send("PUT", "/c/put", "x")
            send("MKCOL", "/c/mkcol")
            transfer("COPY", "/other/x", "/c/copy")
            transfer("MOVE", "/other/x", "/c/move")
            bind("/c", "bind", "/c/a")
            send("PUT", "/other/y", "y")
            changeBinding("REBIND", "/c", "rebind", "/other/y")
        }
        assertEquals(listOf("bind", "copy", "mkcol/", "move", "put", "rebind"), reported.first)
        assertEquals(emptyList(), reported.second)
    }

    @Test
    fun `3_5_1 a mapping that was removed and then created again is changed, not removed`() = changeTest {
        val reported = changes("infinite") {
            send("DELETE", "/c/a")
            send("PUT", "/c/a", "x")
            send("DELETE", "/c/d")
            send("MKCOL", "/c/d")
            send("PUT", "/c/d/e", "x")
            send("DELETE", "/c/b")
            send("MKCOL", "/c/b")
        }
        assertEquals(listOf("a", "b/", "d/", "d/e") to emptyList(), reported)
    }

    @Test
    fun `3_5_1 a member whose entity tag has changed`() = changeTest {
        val before = send("HEAD", "/c/a").headers["ETag"]
        val reported = changes { send("PUT", "/c/a", "y") } // the same length
        assertEquals(listOf("a") to emptyList(), reported)
        assertEquals(false, before == send("HEAD", "/c/a").headers["ETag"])
        assertEquals(emptyList<String>() to emptyList(), changes { send("GET", "/c/a") })
    }

    @Test
    fun `3_5_1 what replaced a member`() = changeTest {
        send("PUT", "/other/x", "x")
        assertEquals(listOf("a", "b") to emptyList(), changes {
            transfer("MOVE", "/other/x", "/c/a")
            transfer("COPY", "/c/a", "/c/b")
        })
    }

    @Test
    fun `3_5_2 members whose mapping was removed`() = changeTest {
        for (name in listOf("moved", "unbound", "rebound")) send("PUT", "/c/$name", "x")
        val reported = changes {
            send("DELETE", "/c/a")
            transfer("MOVE", "/c/moved", "/other/moved")
            changeBinding("UNBIND", "/c", "unbound")
            changeBinding("REBIND", "/other", "rebound", "/c/rebound")
        }
        assertEquals(emptyList<String>() to listOf("a", "moved", "rebound", "unbound"), reported)
    }

    @Test
    fun `3_5_2 a collection that was removed, without its members`() = changeTest {
        assertEquals(emptyList<String>() to listOf("d/"), changes { send("DELETE", "/c/d") })
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/e", "x")
        assertEquals(emptyList<String>() to listOf("d/"), changes("infinite") { send("DELETE", "/c/d") })
    }

    @Test
    fun `3_5_2 a collection that was renamed`() = changeTest {
        val reported = changes("infinite") { transfer("MOVE", "/c/d", "/c/new") }
        assertEquals(listOf("new/", "new/e") to listOf("d/"), reported)
    }

    @Test
    @Ignore("D-6578-1: a member that was added and removed between two snapshots is in neither")
    fun `3_5_2 a member that was added and then removed`() = changeTest {
        val reported = changes {
            send("PUT", "/c/new", "x")
            send("DELETE", "/c/new")
        }
        assertEquals(emptyList<String>() to listOf("new"), reported)
    }
}
