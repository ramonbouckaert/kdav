package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.acl
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.grant
import io.bouckaert.kdav.storage.Permissions
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.FilePermissions
import io.bouckaert.kdav.storage.filesystem.FileSystem
import io.bouckaert.kdav.testFileSystem
import io.bouckaert.kdav.webDavTest
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** An application may not allow native calls. Then there is no way to read ACLs, or to identify files. */
class AclPropertiesTest {
    private val fileSystem = testFileSystem().let { real ->
        object : FileSystem by real {
            override val permissions = object : FilePermissions by real.permissions {
                override fun of(entry: Entry): Permissions? = null
            }

            override fun id(path: Path): UUID? = null
        }
    }

    private fun test(test: suspend WebDavTestScope.() -> Unit) {
        lateinit var directory: Path
        webDavTest(
            root = { empty -> empty.also { directory = it } },
            wrap = { changedStore(directory, fileSystem) },
            test = test,
        )
    }

    @Test
    fun `without native calls there are no properties that need them`() = test {
        send("PUT", "/a", "x")
        val missing = setOf("owner", "group", "acl", "resource-id")
        val body = "<propfind xmlns='DAV:'><prop>${missing.joinToString("") { "<$it/>" }}<getetag/></prop></propfind>"
        val result = propfind("/a", body = body)
        assertEquals(missing.map { davName(it) }.toSet(), result.properties("/a", 404).keys)
        assertEquals(setOf(davName("getetag")), result.properties("/a").keys)
        val users = "/.kdav-principals/users/"
        val id = propfind(users, body = "<propfind xmlns='DAV:'><prop><resource-id/></prop></propfind>")
        assertEquals(setOf(davName("resource-id")), id.properties(users, 404).keys)
    }

    @Test
    fun `without native calls an ACL can neither be changed nor searched`() = test {
        send("PUT", "/a", "x")
        assertEquals(501, acl("/a", grant("owner", "read")).status.value)
        val report = "<acl-principal-prop-set xmlns='DAV:'/>"
        assertEquals(emptyList(), multiStatus(send("REPORT", "/a", report)).hrefs)
    }
}
