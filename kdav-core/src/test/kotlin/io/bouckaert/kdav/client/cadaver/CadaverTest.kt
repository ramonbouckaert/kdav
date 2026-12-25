package io.bouckaert.kdav.client.cadaver

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.DigestClient
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import io.bouckaert.kdav.dav
import javax.xml.namespace.QName
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** cadaver, a WebDAV client for the terminal. Recorded from cadaver 0.28 with neon 0.36.0 in December 2026. */
class CadaverTest {
    private val headers = arrayOf("User-Agent: cadaver/0.28 neon/0.36.0", "Connection: TE", "TE: trailers")

    private fun session(test: ClientTestScope.() -> Unit) = clientTest(*headers, test = test)

    private val colour = QName("http://webdav.org/cadaver/custom-properties/", "colour")

    private fun ClientTestScope.propfind(status: Int, path: String, content: String, depth: Int = 0) = expect(
        status, "PROPFIND $path", "Depth: $depth", "Content-Type: application/xml",
        body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<propfind xmlns=\"DAV:\">$content</propfind>\n",
    )

    /** What cadaver asks before most commands. */
    private fun ClientTestScope.info(status: Int, path: String, depth: Int = 0) = propfind(
        status, path, """
            <prop>
            <getcontentlength xmlns="DAV:"/>
            <getlastmodified xmlns="DAV:"/>
            <executable xmlns="http://apache.org/dav/props/"/>
            <resourcetype xmlns="DAV:"/>
            <checked-in xmlns="DAV:"/>
            <checked-out xmlns="DAV:"/>
            </prop>
        """.trimIndent(), depth,
    )

    @Test
    fun `files and folders`() = session {
        assertContains(expect(200, "OPTIONS /", "Keep-Alive: ").list("DAV"), "1")
        info(207, "/")
        expect(201, "PUT /a.txt", body = "hello\n")
        val members = info(207, "/", 1).multiStatus
        assertEquals("6", members.value("/a.txt", "getcontentlength"))
        expect(201, "MKCOL /dir/")
        info(207, "/dir/")
        expect(201, "PUT /dir/b.txt", body = "hello\n")

        info(404, "/c.txt")
        expect(201, "COPY /a.txt", "Depth: infinity", "Destination: $server/c.txt", "Overwrite: T")
        expect(201, "MOVE /c.txt", "Destination: $server/d%20%c3%a9.txt", "Overwrite: T")
        assertEquals("hello\n", directory.resolve("d é.txt").readText())
        assertEquals("hello\n", expect(200, "GET /a.txt").text)

        expect(204, "DELETE /d%20%c3%a9.txt")
        info(207, "/dir") // without the slash, unlike the next
        expect(204, "DELETE /dir/")
        assertFalse(directory.resolve("dir").exists())
    }

    @Test
    fun properties() = session {
        expect(201, "PUT /a.txt", body = "hello\n")
        val change = expect(
            207, "PROPPATCH /a.txt", "Content-Type: application/xml",
            body = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n<D:propertyupdate xmlns:D=\"DAV:\"><D:set><D:prop>" +
                "<colour xmlns=\"${colour.namespaceURI}\">red</colour></D:prop></D:set>\n</D:propertyupdate>\n",
        ).multiStatus
        assertEquals(setOf(colour), change.properties("/a.txt").keys)
        val value = propfind(207, "/a.txt", "<prop>\n<colour xmlns=\"${colour.namespaceURI}\"/>\n</prop>").multiStatus
        assertEquals("red", value.properties("/a.txt").getValue(colour).textContent)
        val names = propfind(207, "/a.txt", "<propname/>").multiStatus.properties("/a.txt").keys
        assertContains(names, colour)
        assertContains(names, dav("getlastmodified"))
    }

    @Test
    fun `lock a file`() = session {
        directory.resolve("a.txt").writeText("old")
        // It doesn't say how long, or for whom.
        val answer = expect(
            200, "LOCK /a.txt", "Content-Type: application/xml", "Depth: 0", body = """
                <?xml version="1.0" encoding="utf-8"?>
                <lockinfo xmlns='DAV:'>
                 <lockscope><exclusive/></lockscope>
                <locktype><write/></locktype></lockinfo>

            """.trimIndent(),
        )
        val token = answer.lockToken
        assertEquals(null, answer.lock.owner)
        expect(204, "PUT /a.txt", "If: <$server/a.txt> (<$token>)", body = "hello\n")
        val locks = propfind(207, "/a.txt", "<prop>\n<lockdiscovery xmlns=\"DAV:\"/>\n</prop>").multiStatus
        assertContains(locks.value("/a.txt", "lockdiscovery")!!, token)
        expect(204, "UNLOCK /a.txt", "Lock-Token: <$token>")
        assertEquals("hello\n", directory.resolve("a.txt").readText())
    }

    /** neon, which davfs2 uses too, prefers SHA-256 and puts quotes around values that don't need them. */
    @Test
    fun `log in`() = clientTest(
        *headers,
        authentication = Authentication(listOf(Account(User("alice"), PasswordHash.of("alice", "s é")))),
    ) {
        val alice = DigestClient("alice", "s é")
        val challenge = alice.challenge(expect(401, "OPTIONS /").all("WWW-Authenticate"))
        val quoted = mapOf("algorithm" to "\"SHA-256\"", "qop" to "\"auth\"")
        val uris = listOf("OPTIONS" to "/", "PUT" to "/a%20%c3%a9.txt")
        for ((index, request) in uris.withIndex()) {
            val (method, uri) = request
            val authorization = alice.authorization(challenge, method, uri, count = index + 1, changes = quoted)
            val body = if (method == "PUT") "hello\n" else null
            expect(if (method == "PUT") 201 else 200, "$method $uri", "Authorization: $authorization", body = body)
        }
        assertEquals("hello\n", directory.resolve("a é.txt").readText())
    }
}
