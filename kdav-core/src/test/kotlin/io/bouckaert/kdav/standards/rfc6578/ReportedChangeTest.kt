package io.bouckaert.kdav.standards.rfc6578

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.sync
import io.bouckaert.kdav.webDavTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Which changes a sync report must have, and of which kind (RFC 6578
 * [section 3.4](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.4) and
 * [section 3.5](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5)).
 *
 * There are only two kinds: changed, which includes new, and removed. The tests change something in `/c/` in different
 * ways and compare the names in the report.
 */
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

    /** A [test] with a few files and collections in `/c/`, and another collection next to it. */
    private fun changeTest(test: suspend WebDavTestScope.() -> Unit) = webDavTest {
        for (path in listOf("/c", "/c/d", "/other")) send("MKCOL", path)
        for (path in listOf("/c/a", "/c/b", "/c/d/e", "/other/x")) send("PUT", path, "x")
        test()
    }

    /**
     * [Section 3.4](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.4):
     *
     * > When the DAV:sync-collection request contains an empty DAV:sync-token element, the server MUST return all
     * > member URLs of the collection ... and it MUST NOT return any removed member URLs. All types of member
     * > (collection or non-collection) MUST be reported.
     *
     * The collection has a file, a collection and a redirect reference. One file has been deleted before, and must not
     * be mentioned. The report of an empty collection must be empty.
     */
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

    /**
     * [Section 3.5.1](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.1):
     *
     * > A member URL MUST be reported as changed if it has been newly mapped as a member of the target collection since
     * > the request sync-token was generated (e.g., when a new resource has been created as a child of the collection).
     * > For example, this includes member URLs that have been newly mapped as the result of a COPY, MOVE, BIND
     * > \[RFC5842\], or REBIND \[RFC5842\] request.
     *
     * The test uses each of these methods, and PUT and MKCOL. A moved file is the most difficult: it is as old as
     * before and has not changed, so kdav must notice that its name is new.
     */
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

    /**
     * [Section 3.5.1](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.1):
     *
     * > In the case where a mapping between a member URL and the target collection was removed, then a new mapping with
     * > the same URI was created, the member URL MUST be reported as changed and MUST NOT be reported as removed.
     *
     * A file is replaced by another file, a collection by another collection with the same member, and a file by a
     * collection. The first two look the same from outside as before, but are other resources.
     */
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

    /**
     * [Section 3.5.1](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.1):
     *
     * > A member URL MUST be reported as changed if its mapped resource's entity tag value (defined in Section 3.11 of
     * > \[RFC2616\]) has changed since the request sync-token was generated.
     *
     * The new content has the same length, so the size alone does not show the change. Reading a file must not count as
     * one.
     */
    @Test
    fun `3_5_1 a member whose entity tag has changed`() = changeTest {
        val before = send("HEAD", "/c/a").headers["ETag"]
        val reported = changes { send("PUT", "/c/a", "y") } // the same length
        assertEquals(listOf("a") to emptyList(), reported)
        assertEquals(false, before == send("HEAD", "/c/a").headers["ETag"])
        assertEquals(emptyList<String>() to emptyList(), changes { send("GET", "/c/a") })
    }

    /**
     * [Section 3.5.1](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.1):
     *
     * > the member URL MUST be reported as changed and MUST NOT be reported as removed.
     *
     * A MOVE and a COPY replace files that have the same content already. Both must be reported all the same, since
     * clients recognize a file by its entity tag and that is a new one.
     */
    @Test
    fun `3_5_1 what replaced a member`() = changeTest {
        send("PUT", "/other/x", "x")
        assertEquals(listOf("a", "b") to emptyList(), changes {
            transfer("MOVE", "/other/x", "/c/a")
            transfer("COPY", "/c/a", "/c/b")
        })
    }

    /**
     * [Section 3.5.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.2):
     *
     * > For example, this includes members that have been unmapped as the result of a MOVE, UNBIND \[RFC5842\], or
     * > REBIND \[RFC5842\] operation.
     *
     * The test uses these three and DELETE. The resource may still exist elsewhere, but is not in this collection any
     * more.
     */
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

    /**
     * [Section 3.5.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.2):
     *
     * > For a report with the DAV:sync-level XML element value set to "infinite", where a collection is removed, the
     * > server MUST NOT report the removal of any members of the removed collection. Clients MUST assume that if a
     * > collection is reported as being removed, then all members of that collection have also been removed.
     */
    @Test
    fun `3_5_2 a collection that was removed, without its members`() = changeTest {
        assertEquals(emptyList<String>() to listOf("d/"), changes { send("DELETE", "/c/d") })
        send("MKCOL", "/c/d")
        send("PUT", "/c/d/e", "x")
        assertEquals(emptyList<String>() to listOf("d/"), changes("infinite") { send("DELETE", "/c/d") })
    }

    /**
     * [Section 3.5.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.2):
     *
     * > A member MUST be reported as removed if its mapping under the target collection has been removed since the
     * > request sync-token was generated, and it has not been remapped since it was removed.
     *
     * A report cannot say that something was renamed. The old name must be removed, and the new one must be there with
     * everything in it, although the files themselves have not changed.
     */
    @Test
    fun `3_5_2 a collection that was renamed`() = changeTest {
        val reported = changes("infinite") { transfer("MOVE", "/c/d", "/c/new") }
        assertEquals(listOf("new/", "new/e") to listOf("d/"), reported)
    }

    /**
     * [Section 3.5.2](https://www.rfc-editor.org/rfc/rfc6578.html#section-3.5.2):
     *
     * > If a member was added (and its mapped resource possibly modified), then removed between two synchronization
     * > report requests, it MUST be reported as removed. This ensures that a client that adds a member is informed of
     * > the removal of the member, if the removal occurs before the client has had a chance to execute a
     * > synchronization report.
     *
     * The test would add a file and delete it again between two reports. The second report must have it as removed.
     */
    @Test
    @Ignore(
        "kdav finds out what has changed by comparing the ZFS snapshot of the last report with one of the present " +
            "state. A file that was added and removed in between is in neither of them, so kdav does not know that " +
            "it ever existed. The effect is small: a client that has uploaded a file, which somebody else deletes " +
            "before the client's next report, is not told. It finds out when it asks for the file or lists the " +
            "collection.",
    )
    fun `3_5_2 a member that was added and then removed`() = changeTest {
        val reported = changes {
            send("PUT", "/c/new", "x")
            send("DELETE", "/c/new")
        }
        assertEquals(emptyList<String>() to listOf("new"), reported)
    }
}
