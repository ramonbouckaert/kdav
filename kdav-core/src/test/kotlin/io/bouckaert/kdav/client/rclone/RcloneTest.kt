package io.bouckaert.kdav.client.rclone

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import java.util.Base64
import kotlin.io.path.createDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * [rclone](https://rclone.org/), which copies and synchronizes files.
 *
 * Recorded from rclone 1.60.1 in December 2026, with `vendor = other` in its configuration unless a test says
 * otherwise. It works on several files at the same time, compares sizes and times to find out what to copy, and uses no
 * locks.
 */
class RcloneTest {
    /** What rclone sends with every request. */
    private val headers = arrayOf("User-Agent: rclone/", "Referer: http://localhost/", "Accept-Encoding: gzip")

    /** A [test] with a server that asks for no password. */
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(*headers, test = test)

    /**
     * rclone looks at a file in the same way as it lists a folder: with `Depth: 1` and without a body, which asks for
     * all properties.
     */
    private fun ClientTestScope.propfind(status: Int, path: String) = expect(status, "PROPFIND $path", "Depth: 1")

    /**
     * Uploads a new file and checks its size afterwards, as rclone does. If the size were wrong, rclone would report a
     * failed copy.
     */
    private fun ClientTestScope.upload(path: String, content: String) {
        expect(201, "PUT $path", "Content-Type: text/plain; charset=utf-8", body = content)
        val stored = propfind(207, path).multiStatus
        assertEquals("${content.length}", stored.value(stored.hrefs.single(), "getcontentlength"))
    }

    /**
     * `rclone copy`, with a folder in a folder.
     *
     * Folders are created at the same time, so the inner one can come first. Then 409 tells rclone to create the outer
     * one. If it exists already, 405 must say so, and rclone goes on.
     */
    @Test
    fun `copy a folder to the server`() = session {
        for (path in listOf("/t", "/t/")) propfind(404, path)
        // Folders are made at the same time, so the outer one may not be there yet. Then rclone makes that first.
        expect(409, "MKCOL /t/sub%20dir/")
        expect(404, "PROPFIND /t/sub%20dir/", "Depth: 0")
        expect(201, "MKCOL /t/")
        upload("/t/one.txt", "xxxxxxxxxx")
        expect(405, "MKCOL /t/") // it exists, which is fine
        expect(201, "MKCOL /t/sub%20dir/")
        upload("/t/sub%20dir/two%20%C3%A9.txt", "xxxxxxxxxx")
        assertEquals("xxxxxxxxxx", directory.resolve("t/sub dir/two é.txt").readText())

        val members = propfind(207, "/t/").multiStatus
        assertEquals(setOf("/t/", "/t/one.txt", "/t/sub%20dir/"), members.hrefs.toSet())
    }

    /**
     * With `vendor = nextcloud` or `owncloud`, it also keeps the times of files. It copies a file again if the time on
     * the server is a different one.
     *
     * So the time in the header must be exactly what PROPFIND reports afterwards, for a new file and for one that is
     * replaced. The request also has a checksum, which kdav ignores, and asks for properties of ownCloud, which must be
     * reported as missing.
     *
     * Newer versions can also change only the time. That request is not recorded, but from the source of rclone in
     * December 2026.
     */
    @Test
    fun `keep the time of a file`() = session {
        val body = """
            <?xml version="1.0"?>
            <d:propfind  xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
             <d:prop>
              <d:displayname />
              <d:getlastmodified />
              <d:getcontentlength />
              <d:resourcetype />
              <d:getcontenttype />
              <oc:checksums />
             </d:prop>
            </d:propfind>

        """.trimIndent()
        fun modified() =
            expect(207, "PROPFIND /one.txt", "Depth: 1", body = body).multiStatus.value("/one.txt", "getlastmodified")

        expect(404, "PROPFIND /one.txt", "Depth: 1", body = body)
        val checksum = "Oc-Checksum: SHA1:87acec17cd9dcd20a716cc2cf67417b71c8a7016"
        val type = "Content-Type: text/plain; charset=utf-8"
        for ((status, time) in listOf(201 to "1700000000", 204 to "1600000000")) {
            expect(status, "PUT /one.txt", type, checksum, "X-Oc-Mtime: $time", body = "0123456789")
            val expected = if (status == 201) "Tue, 14 Nov 2023 22:13:20 GMT" else "Sun, 13 Sep 2020 12:26:40 GMT"
            assertEquals(expected, modified())
        }

        // Newer versions can also change only the time. This is from the source of rclone in December 2026.
        val update = "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n<D:propertyupdate xmlns:D=\"DAV:\">\n <D:set>\n" +
            "  <D:prop>\n   <lastmodified xmlns=\"DAV:\">1700000000</lastmodified>\n  </D:prop>\n </D:set>\n" +
            "</D:propertyupdate>\n"
        val answer = expect(207, "PROPPATCH /one.txt", body = update).multiStatus
        assertEquals(1, answer.properties("/one.txt").size)
        assertEquals("Tue, 14 Nov 2023 22:13:20 GMT", modified())
    }

    /**
     * `rclone cat`, for a whole file and for a part of it.
     *
     * rclone does not notice if it gets the whole file instead of a part, and gives its user the wrong bytes.
     */
    @Test
    fun `read a file`() = session {
        directory.resolve("one.txt").writeText("0123456789")
        assertEquals("0123456789", expect(200, "GET /one.txt", "Depth: 0").text)
        // rclone doesn't notice if it gets the whole file instead, and gives its user the wrong part.
        val part = expect(206, "GET /one.txt", "Depth: 0", "Range: bytes=2-4")
        assertEquals(listOf("234", "bytes 2-4/10"), listOf(part.text, part["Content-Range"]))
    }

    /**
     * `rclone moveto` and `rclone copyto` for a file, and then `moveto` for a folder.
     *
     * The content does not have to go through the computer of the user. rclone has made sure that the new name is free,
     * and sends `Overwrite: F`. The folder is moved with everything in it.
     */
    @Test
    fun `move and copy on the server`() = session {
        directory.resolve("t").createDirectory().resolve("one.txt").writeText("x")
        propfind(404, "/t/three.txt")
        expect(405, "MKCOL /t/")
        expect(201, "MOVE /t/one.txt", "Destination: $server/t/three.txt", "Overwrite: F")
        expect(201, "COPY /t/three.txt", "Destination: $server/t/four.txt", "Overwrite: F")
        for (path in listOf("/u", "/u/")) propfind(404, path)
        expect(201, "MOVE /t/", "Destination: $server/u/", "Overwrite: F")
        val moved = directory.resolve("u").listDirectoryEntries().map { it.name }
        assertEquals(setOf("four.txt", "three.txt"), moved.toSet())
    }

    /**
     * `rclone sync`, when files and folders are missing in the source, and `rclone purge`.
     *
     * sync deletes the files first, and then the folders from the inside out.
     */
    @Test
    fun `delete what is no longer there`() = session {
        directory.resolve("u").createDirectory().resolve("sub dir").createDirectory().resolve("é.txt").writeText("x")
        for (path in listOf("/u", "/u/", "/u/sub%20dir/")) propfind(207, path)
        expect(204, "DELETE /u/sub%20dir/%C3%A9.txt")
        assertEquals(1, propfind(207, "/u/sub%20dir/").multiStatus.hrefs.size)
        expect(204, "DELETE /u/sub%20dir/")
        expect(204, "DELETE /u/")
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    /** `rclone about`, which needs both properties from RFC 4331. */
    @Test
    fun `free space`() = session {
        val quota = expect(
            207, "PROPFIND /", "Depth: 0", body = """
                <?xml version="1.0" ?>
                <D:propfind xmlns:D="DAV:">
                 <D:prop>
                  <D:quota-available-bytes/>
                  <D:quota-used-bytes/>
                 </D:prop>
                </D:propfind>

            """.trimIndent(),
        ).multiStatus
        assertEquals(2, quota.properties("/").size)
    }

    /**
     * rclone knows only Basic, so it can log in only over HTTPS.
     *
     * It sends the password with the first request, without waiting for 401. Over a secure connection this must work at
     * once. Over plain HTTP kdav must refuse it, although the password is right, and must not even offer Basic.
     */
    @Test
    fun `log in`() {
        val methods = setOf(LoginMethod.Digest, LoginMethod.Basic)
        val accounts = listOf(Account(User("alice"), PasswordHash.of("alice", "s é"), methods))
        val basic = "Authorization: Basic ${Base64.getEncoder().encodeToString("alice:s é".toByteArray())}"
        clientTest(*headers, basic, authentication = Authentication(accounts, isSecure = true)) {
            propfind(207, "/")
            expect(201, "PUT /a.txt", body = "hello")
        }
        clientTest(*headers, basic, authentication = Authentication(accounts, isSecure = false)) {
            val offers = propfind(401, "/").all("WWW-Authenticate")
            assertFalse(offers.any { it.startsWith("Basic") }, "$offers")
        }
    }
}
