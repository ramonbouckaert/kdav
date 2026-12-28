package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PropertyReaderTest {
    private fun read(answer: String): Map<String, Properties> = buildMap {
        readProperties(answer.byteInputStream()) { href, properties -> put(href, properties) }
    }

    @Test
    fun `only properties that exist count`() {
        val properties = read(
            """<?xml version="1.0"?><x:multistatus xmlns:x="DAV:"><x:response><x:href> /a </x:href>
            <x:propstat><x:prop><x:getcontentlength>5</x:getcontentlength><x:getetag>"e"</x:getetag>
            <x:getlastmodified>Sun, 06 Nov 1994 08:49:37 GMT</x:getlastmodified></x:prop>
            <x:status>HTTP/1.1 200 OK</x:status></x:propstat>
            <x:propstat><x:prop><x:quota-used-bytes/></x:prop><x:status>HTTP/1.1 404 Not Found</x:status></x:propstat>
            </x:response></x:multistatus>""",
        ).getValue("/a")
        assertEquals(5, properties.size)
        assertEquals("\"e\"", properties.etag)
        assertEquals(Instant.ofEpochSecond(784111777), properties.modified)
        assertNull(properties.used)
        assertNull(properties.target)
    }

    @Test
    fun `an exact time counts more`() {
        val coarse = "<getlastmodified>Sun, 06 Nov 1994 08:49:37 GMT</getlastmodified>"
        fun exact(time: String) = "<modified xmlns=\"tag:bouckaert.io,2026:kdav\">$time</modified>"
        for ((properties, expected) in listOf(
            coarse + exact("1994-11-06T08:49:37.000000001Z") to "1994-11-06T08:49:37.000000001Z",
            exact("1994-11-06T08:49:37.5Z") + coarse to "1994-11-06T08:49:37.5Z",
            coarse + exact("now") to "1994-11-06T08:49:37Z",
            "$coarse<modified>1994-11-06T08:49:37.5Z</modified>" to "1994-11-06T08:49:37Z",
        )) {
            val answer = "<multistatus xmlns=\"DAV:\"><response><href>/a</href><propstat><prop>$properties</prop>" +
                "<status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"
            assertEquals(Instant.parse(expected), read(answer).getValue("/a").modified, properties)
        }
    }

    @Test
    fun `a link has another URL in it`() {
        val answer = """<multistatus xmlns="DAV:">
            <response><href>/link</href><propstat><prop><resourcetype><redirectref/>
            </resourcetype><reftarget><href>../b</href></reftarget></prop><status>HTTP/1.1 200 OK</status></propstat>
            </response></multistatus>"""
        assertEquals("../b", read(answer).getValue("/link").target)
    }

    @Test
    fun `what is not understood is left out`() {
        val answer = """<multistatus xmlns="DAV:">
            <response><href>/a</href><status>HTTP/1.1 403 Forbidden</status></response>
            <response><propstat><prop/><status>HTTP/1.1 200 OK</status></propstat></response>
            <response><href>/b</href><propstat><prop><getcontentlength>many</getcontentlength><getlastmodified>now
            </getlastmodified></prop><status>200</status></propstat></response>
            <response><href>/c</href><propstat><prop><getcontentlength>many</getcontentlength><getlastmodified>now
            </getlastmodified></prop><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"""
        val (href, properties) = read(answer).entries.single()
        assertEquals("/c", href)
        assertNull(properties.size)
        assertNull(properties.modified)
    }

    @Test
    fun `an answer that is not XML is an error`() {
        for (answer in listOf("", "<html>", "<multistatus xmlns=\"DAV:\"><response><href>/a</href>")) {
            assertFailsWith<IOException>(answer) { read(answer) }
        }
    }

    /** Otherwise, a few lines could expand to any number of them. */
    @Test
    fun `entities are not expanded`() {
        val answer = "<!DOCTYPE a [<!ENTITY b \"/c\">]><multistatus xmlns=\"DAV:\"><response><href>&b;</href>" +
            "<propstat><prop/><status>HTTP/1.1 200 OK</status></propstat></response></multistatus>"
        assertTrue(runCatching { read(answer) }.getOrDefault(emptyMap()).keys.none { "c" in it })
    }

    @Test
    fun `every status counts, wherever it is`() {
        val answer = """<multistatus xmlns="DAV:"><response><href>/a</href><status>HTTP/1.1 423 Locked</status>
            <error><status>HTTP/1.1 500 Error</status></error></response>
            <response><href>/b</href><propstat><prop/><status>HTTP/1.1 200 OK</status></propstat>
            <propstat><prop/><status>what</status></propstat></response></multistatus>"""
        assertEquals(listOf(423, 200, 0), readStatuses(answer.byteInputStream()))
        assertEquals(emptyList(), readStatuses("<multistatus xmlns=\"DAV:\"/>".byteInputStream()))
    }
}
