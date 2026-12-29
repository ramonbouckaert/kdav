package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.Privilege.Bind
import io.bouckaert.kdav.Privilege.ReadContent
import io.bouckaert.kdav.Privilege.ReadProperties
import io.bouckaert.kdav.Privilege.Unbind
import io.bouckaert.kdav.Privilege.WriteAcl
import io.bouckaert.kdav.Privilege.WriteContent
import io.bouckaert.kdav.Privilege.WriteProperties
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.place
import io.bouckaert.kdav.userWithout
import io.bouckaert.kdav.webDavTest
import kotlin.io.path.createDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class UserRightsTest {
    @Test
    fun `a user cannot do what is denied to them`() {
        val setup = mapOf("/a" to "PUT", "/b" to "PUT", "/c" to "MKCOL", "/d" to "MKCOL")
        val toReference = "Apply-To-Redirect-Ref" to "T"
        val update = arrayOf("Content-Type" to "application/x-sabredav-partialupdate", "X-Update-Range" to "append")
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        val isDenied: Map<String, Pair<Set<Privilege>, suspend WebDavTestScope.() -> Int>> = mapOf(
            "OPTIONS" to (setOf(ReadProperties) to { status("OPTIONS", "/a") }),
            "GET" to (setOf(ReadContent) to { status("GET", "/a") }),
            "GET of a collection" to (setOf(ReadProperties) to { status("GET", "/c/") }),
            "GET of a mount document" to (setOf(ReadProperties) to { status("GET", "/c/?action=davmount") }),
            "PROPFIND" to (setOf(ReadProperties) to { status("PROPFIND", "/") }),
            "PUT over a file" to (setOf(WriteContent) to { status("PUT", "/a", body = "new") }),
            "PUT" to (setOf(Bind) to { status("PUT", "/new", body = "new") }),
            "PATCH" to (setOf(WriteContent) to { status("PATCH", "/a", *update, body = "new") }),
            "PATCH of nothing" to (setOf(Bind) to { status("PATCH", "/new", *update, body = "new") }),
            "POST" to (setOf(Bind) to { status("POST", "/", body = "new") }),
            "MKCOL" to (setOf(Bind) to { status("MKCOL", "/new") }),
            "DELETE" to (setOf(Unbind) to { status("DELETE", "/a") }),
            "PROPPATCH" to (setOf(WriteProperties) to { status("PROPPATCH", "/a", body = patch) }),
            "LOCK of a file" to (setOf(WriteContent) to { status("LOCK", "/a", body = lockInfo()) }),
            "LOCK" to (setOf(Bind) to { status("LOCK", "/new", body = lockInfo()) }),
            "COPY" to (setOf(ReadContent, ReadProperties, Bind) to { transfer("COPY", "/a", "/new").status.value }),
            "COPY over a file" to (setOf(ReadContent, ReadProperties, WriteContent, WriteProperties) to {
                transfer("COPY", "/a", "/b").status.value
            }),
            "COPY over a collection" to
                (Privilege.entries.toSet() - WriteAcl - ReadContent to { transfer("COPY", "/c", "/d").status.value }),
            "MOVE" to (setOf(Bind, Unbind) to { transfer("MOVE", "/a", "/new").status.value }),
            "MOVE over a file" to (setOf(Bind, Unbind) to { transfer("MOVE", "/a", "/b").status.value }),
            "BIND" to
                (setOf(ReadContent, ReadProperties, Bind) to { changeBinding("BIND", "/", "new", "/a").status.value }),
            "BIND over a file" to (setOf(ReadContent, ReadProperties, Bind, Unbind) to {
                changeBinding("BIND", "/", "b", "/a").status.value
            }),
            "REBIND" to (setOf(Bind, Unbind) to { changeBinding("REBIND", "/", "new", "/a").status.value }),
            "UNBIND" to (setOf(Unbind) to { changeBinding("UNBIND", "/", "a").status.value }),
            "ORDERPATCH" to (setOf(WriteProperties) to { orderpatch("/", place("a", "<last/>")).status.value }),
            "PUT over a file at a position" to (setOf(WriteContent, Bind) to {
                status("PUT", "/a", "Position" to "last", body = "new")
            }),
            "REPORT" to (setOf(ReadProperties) to { status("REPORT", "/a", body = "<expand-property xmlns='DAV:'/>") }),
            "ACL" to (setOf(WriteAcl) to {
                val owner = "<principal><property><owner/></property></principal>"
                val privileges = "<privilege><read/></privilege><privilege><write/></privilege>"
                status("ACL", "/a", body = "<acl xmlns='DAV:'><ace>$owner<grant>$privileges</grant></ace></acl>")
            }),
            "any method on a reference" to (setOf(ReadProperties) to { status("DELETE", "/ref") }),
            "MKREDIRECTREF" to (setOf(Bind) to { changeRedirect("MKREDIRECTREF", "/new", "/a").status.value }),
            "UPDATEREDIRECTREF" to (setOf(WriteProperties) to {
                changeRedirect("UPDATEREDIRECTREF", "/ref", "/b", null, toReference).status.value
            }),
        )
        for (denied in Privilege.entries) for ((name, request) in isDenied) {
            var restricted = emptySet<Privilege>()
            webDavTest(user = { userWithout("a", restricted) }) {
                for ((path, method) in setup) send(method, path, if (method == "PUT") "old" else null)
                redirect("/ref", "/a")
                restricted = setOf(denied)
                val (needed, send) = request
                val status = send()
                assertEquals(denied in needed, status == 403, "$name without $denied got $status")
                if (status != 403) return@webDavTest
                restricted = emptySet()
                assertEquals("/a", send("GET", "/ref").headers["Redirect-Ref"])
                val paths = propfind("/", "1").hrefs.map { it.trimEnd('/').ifEmpty { "/" } }.toSet()
                assertEquals(setup.keys + "/ref" + "/", paths)
                assertEquals(listOf("old", "old"), listOf(text("/a"), text("/b")))
            }
        }
    }

    @Test
    fun `nothing can be said about a root that cannot be opened`() {
        webDavTest(root = { it.resolve("private/root").apply { parent.createDirectory(); createDirectory() } }) {
            assertEquals(207, status("PROPFIND", "/", "Depth" to "0"))
            directory.resolve("private").toFile().setExecutable(false)
            for (path in listOf("/", "/a", "/a/b")) assertEquals(403, status("GET", path), path)
        }
    }
}
