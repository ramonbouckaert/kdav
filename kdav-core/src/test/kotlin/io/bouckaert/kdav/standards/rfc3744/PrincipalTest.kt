package io.bouckaert.kdav.standards.rfc3744

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.pretendUsersTest
import io.bouckaert.kdav.propfindAs
import io.bouckaert.kdav.qName
import org.w3c.dom.Element
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Principals, which are users and groups as resources with a URL, and their properties (RFC 3744
 * [section 4](https://www.rfc-editor.org/rfc/rfc3744.html#section-4)).
 *
 * The users are pretend ones. alice is in a group with the same name and in `staff`, and bob is in `staff` only. What
 * principals may do is in the other classes of this package, and how they are found is in [AclReportTest].
 */
class PrincipalTest {
    /** The property [name] of the resource at [path], as this [user] sees it. */
    private suspend fun WebDavTestScope.property(user: String, path: String, name: String): Element =
        propfindAs(user, path, "<prop><$name/></prop>").properties(path).getValue(davName(name))

    /** The URLs in a property that has nothing but URLs. */
    private suspend fun WebDavTestScope.hrefs(user: String, path: String, name: String): List<String> =
        property(user, path, name).childElements.onEach { assertEquals(davName("href"), it.qName) }
            .map { it.textContent }

    /** The principal of a [user]. */
    private suspend fun WebDavTestScope.self(user: String) = hrefs(user, "/", "current-user-principal").single()

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc3744.html#section-4):
     *
     * > A principal MUST have a non-empty DAV:displayname property ..., and a DAV:resourcetype property ...
     * > Additionally, a principal MUST report the DAV:principal XML element in the value of the DAV:resourcetype
     * > property.
     *
     * This looks at alice and at both of alice's groups, since a group is a principal too
     * ([section 2](https://www.rfc-editor.org/rfc/rfc3744.html#section-2)).
     */
    @Test
    fun `4 a principal has a displayname and the principal resource type`() = pretendUsersTest {
        for (path in hrefs("alice", self("alice"), "group-membership") + self("alice")) {
            assertTrue(property("alice", path, "displayname").textContent.isNotEmpty())
            val types = property("alice", path, "resourcetype").childElements.map { it.qName }
            assertEquals(listOf(davName("principal")), types)
        }
    }

    /**
     * [Section 4](https://www.rfc-editor.org/rfc/rfc3744.html#section-4):
     *
     * > Since it can be expensive for a server to retrieve access control information, the name and value of these
     * > properties SHOULD NOT be returned by a PROPFIND allprop request
     *
     * Only the name and the type may be in the answer. `propname` must list the others, so they are there and a client
     * can find them.
     */
    @Test
    fun `4 allprop leaves out the other properties of principals`() = pretendUsersTest {
        val path = self("alice")
        val expected = setOf(davName("displayname"), davName("resourcetype"))
        assertEquals(expected, propfindAs("alice", path, "<allprop/>").properties(path).keys)
        val all: Set<QName> = propfindAs("alice", path, "<propname/>").properties(path).keys
        for (name in listOf("alternate-URI-set", "principal-URL", "group-membership")) {
            assertTrue(davName(name) in all, name)
        }
    }

    /**
     * [Section 4.1](https://www.rfc-editor.org/rfc/rfc3744.html#section-4.1):
     *
     * > Support for this property is REQUIRED, and the value is empty if no alternate URI exists for the principal.
     *
     * kdav has no other sources of information about its users, so there is never a URL in it. The property must exist
     * all the same.
     */
    @Test
    fun `4_1 alternate-URI-set is empty without alternates`() = pretendUsersTest {
        assertEquals(emptyList(), hrefs("alice", self("alice"), "alternate-URI-set"))
    }

    /**
     * [Section 4.2](https://www.rfc-editor.org/rfc/rfc3744.html#section-4.2):
     *
     * > This protected property contains the URL that MUST be used to identify this principal in an ACL request.
     * > Support for this property is REQUIRED.
     *
     * A principal in kdav has one URL only. So the property has the same URL that was requested, for a user and for
     * groups.
     */
    @Test
    fun `4_2 principal-URL identifies the principal`() = pretendUsersTest {
        for (path in hrefs("alice", self("alice"), "group-membership") + self("alice")) {
            assertEquals(listOf(path), hrefs("alice", path, "principal-URL"))
        }
    }

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc3744.html#section-4.4):
     *
     * > This protected property identifies the groups in which the principal is directly a member. ... Support for this
     * > property is REQUIRED.
     *
     * The URLs must lead to groups with the right names, and both users must have the same URL for the group that they
     * share. For a group the property is empty: groups on Linux have only users in them.
     */
    @Test
    fun `4_4 group-membership identifies the groups that a principal is in`() = pretendUsersTest {
        suspend fun groups(user: String) = hrefs(user, self(user), "group-membership")
        suspend fun names(user: String) = groups(user).map { property(user, it, "displayname").textContent }
        assertEquals(listOf("alice", "staff"), names("alice"))
        assertEquals(listOf("staff"), names("bob"))
        assertEquals(groups("bob").single(), groups("alice")[1])
        // Linux groups cannot be in other groups.
        for (group in groups("alice")) assertEquals(emptyList(), hrefs("alice", group, "group-membership"))
    }
}
