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

class PrincipalTest {
    private suspend fun WebDavTestScope.property(user: String, path: String, name: String): Element =
        propfindAs(user, path, "<prop><$name/></prop>").properties(path).getValue(davName(name))

    private suspend fun WebDavTestScope.hrefs(user: String, path: String, name: String): List<String> =
        property(user, path, name).childElements.onEach { assertEquals(davName("href"), it.qName) }
            .map { it.textContent }

    private suspend fun WebDavTestScope.self(user: String) = hrefs(user, "/", "current-user-principal").single()

    @Test
    fun `4 a principal has a displayname and the principal resource type`() = pretendUsersTest {
        for (path in hrefs("alice", self("alice"), "group-membership") + self("alice")) {
            assertTrue(property("alice", path, "displayname").textContent.isNotEmpty())
            val types = property("alice", path, "resourcetype").childElements.map { it.qName }
            assertEquals(listOf(davName("principal")), types)
        }
    }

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

    @Test
    fun `4_1 alternate-URI-set is empty without alternates`() = pretendUsersTest {
        assertEquals(emptyList(), hrefs("alice", self("alice"), "alternate-URI-set"))
    }

    @Test
    fun `4_2 principal-URL identifies the principal`() = pretendUsersTest {
        for (path in hrefs("alice", self("alice"), "group-membership") + self("alice")) {
            assertEquals(listOf(path), hrefs("alice", path, "principal-URL"))
        }
    }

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
