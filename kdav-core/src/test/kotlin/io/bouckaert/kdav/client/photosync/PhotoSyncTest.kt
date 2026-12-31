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

/** 1,700,000,000 seconds after the start of 1970, as HTTP writes it. */
private const val DATE = "Tue, 14 Nov 2023 22:13:20 GMT"

/**
 * [PhotoSync](https://www.photosync-app.com/) by touchbyte, which copies photos and videos from a phone.
 *
 * It has not been recorded. The order of the requests is from the
 * [server log](https://github.com/haiwen/seafile/issues/2723) of someone who used it on an iPhone in November 2023, and
 * the names on Android are from [another log](https://github.com/photoprism/photoprism/issues/2647). Neither has any
 * headers, so those are guesses.
 *
 * With its option "Preserve File Dates", it tries several extensions of WebDAV that are not in any standard. The makers
 * do not say which, but go_media_downloader, a server that supports the option, takes the header `X-OC-Mtime` and a
 * PROPPATCH of one of several properties.
 */
class PhotoSyncTest {
    /**
     * A [test] with a server that asks for no password. There are no usual headers, because nobody has published them.
     */
    private fun session(test: ClientTestScope.() -> Unit) = clientTest(test = test)

    /** The modification time of a file, as PROPFIND reports it. */
    private fun ClientTestScope.modified(path: String) =
        expect(207, "PROPFIND $path", "Depth: 0").multiStatus.value(path, "getlastmodified")

    /** Sets one [property], given as XML. `D` is the prefix of `DAV:`, and `Z` that of Microsoft's properties. */
    private fun ClientTestScope.set(path: String, property: String) = expect(
        207, "PROPPATCH $path", "Content-Type: application/xml",
        body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:propertyupdate xmlns:D=\"DAV:\" " +
            "xmlns:Z=\"urn:schemas-microsoft-com:\"><D:set><D:prop>$property</D:prop></D:set></D:propertyupdate>",
    ).multiStatus

    /**
     * A phone sends a photo and a video, and connects again later.
     *
     * The first time, the folders for the phone and the album are created. The second time, PhotoSync tries the same
     * and must get 405, which it takes as "exists already". Then it lists the album to find out what is missing, so
     * names and sizes must be right.
     *
     * The video comes in chunks, without `Content-Length`. This was the problem in the log: that server could not read
     * them.
     */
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

    /** The names of folders and files have the name of the phone in them, with a space. */
    @Test
    fun `back up from Android`() = session {
        expect(201, "MKCOL /HUAWEI%20LYA-L29")
        expect(201, "MKCOL /HUAWEI%20LYA-L29/Camera")
        val name = "2022-08-25_16-11-15-000_HUAWEI LYA-L29.jpg"
        expect(201, "PUT /HUAWEI%20LYA-L29/Camera/${name.replace(" ", "%20")}", body = "photo")
        assertEquals(listOf(name), directory.resolve("HUAWEI LYA-L29/Camera").listDirectoryEntries().map { it.name })
    }

    /**
     * In version 4.8 for iOS, users can choose between seconds and milliseconds.
     *
     * The header does not say which of the two it has, so kdav must tell them apart by the size of the number. Both
     * must lead to the same time, and must be confirmed with `accepted`. That PhotoSync sends this header is an
     * assumption, as described at the top.
     */
    @Test
    fun `preserve file dates while uploading`() = session {
        for ((name, value) in listOf("seconds" to "1700000000", "milliseconds" to "1700000000123")) {
            val upload = expect(201, "PUT /$name.jpg", "X-OC-Mtime: $value", body = "photo")
            assertEquals("accepted", upload["X-OC-Mtime"])
            assertEquals(DATE, modified("/$name.jpg"), name)
        }
    }

    /**
     * The time is set with a PROPPATCH after the upload.
     *
     * The properties are a guess. The test tries `lastmodified` with seconds, milliseconds and a date, and the one that
     * Windows uses. Each must change the time of the file.
     *
     * go_media_downloader also takes `getlastmodified`, which RFC 4918 section 15.7 says should be protected. kdav
     * refuses that one with 403, and the time from before must stay.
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

    /**
     * The author of Momento, another server, says that PhotoSync may do this.
     *
     * An upload that breaks off then leaves no half photo under the real name. The MOVE must keep the time that came
     * with the upload. In the second part, it replaces a photo that exists.
     */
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

    /**
     * The log shows a first request without a password, and the app logs in after the answer to that.
     *
     * In December 2026, it could not log in to a kdav that offered Digest before Basic, but it could as soon as there
     * was only Basic. So with other users who have Digest, the one for PhotoSync needs [Account.userAgent]. What the
     * app sends in that header is a guess.
     */
    @Test
    fun `log in`() {
        val accounts = listOf(
            Account(User("bob"), PasswordHash.of("bob", "x"), setOf(LoginMethod.Digest)),
            Account(User("alice"), PasswordHash.of("alice", "s é"), setOf(LoginMethod.Basic), Regex("PhotoSync.*")),
        )
        clientTest(authentication = Authentication(accounts, isSecure = true)) {
            val program = "User-Agent: PhotoSync/1.0"
            val offers = expect(401, "OPTIONS /", program).all("WWW-Authenticate")
            assertEquals(listOf("Basic"), offers.map { it.substringBefore(' ') })
            val basic = "Basic ${Base64.getEncoder().encodeToString("alice:s é".toByteArray())}"
            expect(200, "OPTIONS /", program, "Authorization: $basic")
            expect(201, "PUT /a.jpg", program, "Authorization: $basic", "X-OC-Mtime: 1700000000", body = "photo")
        }
    }
}
