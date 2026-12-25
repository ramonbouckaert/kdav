package io.bouckaert.kdav.client.photosync

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.client.ClientTestScope
import io.bouckaert.kdav.client.clientTest
import java.util.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

private const val DATE = "Tue, 14 Nov 2023 22:13:20 GMT"

/**
 * PhotoSync by touchbyte, which copies photos and videos from a phone.
 *
 * It has not been recorded. The order of the requests is from the server log of someone who used it on an iPhone in
 * November 2023 (https://github.com/haiwen/seafile/issues/2723), and the names on Android are from another log
 * (https://github.com/photoprism/photoprism/issues/2647). Neither has any headers, so those are guesses.
 *
 * With its option "Preserve File Dates", it tries several extensions of WebDAV that are not in any standard. The makers
 * do not say which, but go_media_downloader, a server that supports the option, takes the header `X-OC-Mtime` and a
 * PROPPATCH of one of several properties.
 */
class PhotoSyncTest {
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(test = test)

    private fun ClientTestScope.modified(path: String) =
        expect(207, "PROPFIND $path", "Depth: 0").multiStatus.value(path, "getlastmodified")

    private fun ClientTestScope.set(path: String, property: String) = expect(
        207, "PROPPATCH $path", "Content-Type: application/xml",
        body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:propertyupdate xmlns:D=\"DAV:\" " +
            "xmlns:Z=\"urn:schemas-microsoft-com:\"><D:set><D:prop>$property</D:prop></D:set></D:propertyupdate>",
    ).multiStatus

    @Test
    fun `back up photos and videos`() = session {
        directory.resolve("Bilder").createDirectories()
        repeat(2) { count ->
            expect(200, "OPTIONS /Bilder")
            // It makes a folder for the phone and one for the album without asking whether they exist.
            val status = if (count == 0) 201 else 405
            expect(status, "MKCOL /Bilder/iPhone15Pro-CB")
            expect(status, "MKCOL /Bilder/iPhone15Pro-CB/Zuletzt")
            // This is how it finds out which photos the server has already.
            val album = expect(207, "PROPFIND /Bilder/iPhone15Pro-CB/Zuletzt/", "Depth: 1").multiStatus
            assertEquals(1 + count * 2, album.hrefs.size)
            if (count == 0) {
                val folder = "/Bilder/iPhone15Pro-CB/Zuletzt"
                expect(201, "PUT $folder/IMG_3297.HEIC", body = "photo")
                // The server in the log could not read videos, because they come in chunks.
                expect(201, "PUT $folder/IMG_3298.MOV", "Transfer-Encoding: chunked", body = "a longer video")
            } else {
                val video = "/Bilder/iPhone15Pro-CB/Zuletzt/IMG_3298.MOV"
                assertContains(album.hrefs, video)
                assertEquals("14", album.value(video, "getcontentlength"))
            }
        }
        val stored = directory.resolve("Bilder/iPhone15Pro-CB/Zuletzt")
        assertEquals("photo", stored.resolve("IMG_3297.HEIC").readText())
        assertEquals("a longer video", stored.resolve("IMG_3298.MOV").readText())
    }

    @Test
    fun `back up from Android`() = session {
        expect(201, "MKCOL /HUAWEI%20LYA-L29")
        expect(201, "MKCOL /HUAWEI%20LYA-L29/Camera")
        val name = "2022-08-25_16-11-15-000_HUAWEI LYA-L29.jpg"
        expect(201, "PUT /HUAWEI%20LYA-L29/Camera/${name.replace(" ", "%20")}", body = "photo")
        assertEquals(listOf(name), directory.resolve("HUAWEI LYA-L29/Camera").listDirectoryEntries().map { it.name })
    }

    /** In version 4.8 for iOS, users can choose between seconds and milliseconds. */
    @Test
    fun `preserve file dates while uploading`() = session {
        for ((name, value) in listOf("seconds" to "1700000000", "milliseconds" to "1700000000123")) {
            val upload = expect(201, "PUT /$name.jpg", "X-OC-Mtime: $value", body = "photo")
            assertEquals("accepted", upload["X-OC-Mtime"])
            assertEquals(DATE, modified("/$name.jpg"), name)
        }
    }

    /**
     * The properties are a guess. go_media_downloader also takes `getlastmodified`, which RFC 4918 section 15.7 says
     * should be protected.
     */
    @Test
    fun `preserve file dates after uploading`() = session {
        val properties = listOf(
            "<D:lastmodified>1700000000</D:lastmodified>", "<D:lastmodified>1700000000123</D:lastmodified>",
            "<D:lastmodified>$DATE</D:lastmodified>", "<Z:Win32LastModifiedTime>$DATE</Z:Win32LastModifiedTime>",
        )
        for ((index, property) in properties.withIndex()) {
            expect(201, "PUT /$index.jpg", body = "photo")
            assertEquals(1, set("/$index.jpg", property).properties("/$index.jpg").size, property)
            assertEquals(DATE, modified("/$index.jpg"), property)
        }
        // The one that is protected changes nothing, and does not undo a date that was accepted before.
        val answer = set("/0.jpg", "<D:getlastmodified>Sun, 13 Sep 2020 12:26:40 GMT</D:getlastmodified>")
        assertEquals(1, answer.properties("/0.jpg", 403).size)
        assertEquals(DATE, modified("/0.jpg"))
    }

    /** The author of Momento, another server, says that PhotoSync may do this. */
    @Test
    fun `upload under another name first`() = session {
        directory.resolve("photo.jpg").writeText("old")
        expect(201, "PUT /.uploading.jpg", "X-OC-Mtime: 1700000000", body = "photo")
        expect(201, "MOVE /.uploading.jpg", "Destination: $server/new.jpg")
        assertEquals(DATE, modified("/new.jpg"))
        expect(201, "PUT /.uploading.jpg", body = "new")
        expect(204, "MOVE /.uploading.jpg", "Destination: $server/photo.jpg")
        assertEquals("new", directory.resolve("photo.jpg").readText())
        assertEquals(2, directory.listDirectoryEntries().size)
    }

    /** The log shows a first request without a password. How the app logs in is a guess. */
    @Test
    fun `log in`() {
        val methods = setOf(LoginMethod.Digest, LoginMethod.Basic)
        val accounts = listOf(Account(User("alice"), PasswordHash.of("alice", "s é"), methods))
        clientTest(authentication = Authentication(accounts, isSecure = true)) {
            assertContains(expect(401, "OPTIONS /").all("WWW-Authenticate").joinToString(), "Basic")
            val basic = "Basic ${Base64.getEncoder().encodeToString("alice:s é".toByteArray())}"
            expect(200, "OPTIONS /", "Authorization: $basic")
            expect(201, "PUT /a.jpg", "Authorization: $basic", "X-OC-Mtime: 1700000000", body = "photo")
        }
    }
}
