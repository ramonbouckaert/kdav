package io.bouckaert.kdav.standards.rfc9112

import io.bouckaert.kdav.client.clientTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * How requests are sent over a connection (RFC 9112). Most of this is the business of Ktor and Netty. The tests are
 * about what kdav has to do itself, or what would destroy files if it went wrong.
 *
 * They go over a real connection and write each request themselves, because no HTTP library would send these.
 */
class MessageTest {
    private val host = "Host: localhost"

    /**
     * [Section 2.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-2.2):
     *
     * > In the interest of robustness, a server that is expecting to receive and parse a request-line SHOULD ignore at
     * > least one empty line (CRLF) received prior to the request-line.
     *
     * Some clients send an empty line after the body of a request, which arrives before the next one.
     */
    @Test
    fun `2_2 an empty line before a request is ignored`() = clientTest {
        assertEquals(201, sendRaw("PUT /a HTTP/1.1", host, "Content-Length: 1", "", "x").status)
        assertEquals("x", sendRaw("", "GET /a HTTP/1.1", host, "", "").text)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2):
     *
     * > A server MUST respond with a 400 (Bad Request) status code to any HTTP/1.1 request message that lacks a Host
     * > header field and to any request message that contains more than one Host header field line or a Host header
     * > field with an invalid field value.
     *
     * A server that is known by several names uses this header to tell them apart, and kdav puts it in the URLs that it
     * sends. The invalid ones have a character that no name can have, or a user or a path, or an address without its
     * end.
     */
    @Test
    fun `3_2 a request needs one valid Host`() = clientTest {
        expect(201, "PUT /a", body = "x")
        fun get(vararg headers: String): Int =
            sendRaw("GET /a HTTP/1.1", *headers, "", "").status.also { disconnect() }

        assertEquals(400, get())
        assertEquals(400, get(host, host))
        for (invalid in listOf("a b", "a/b", "a?b", "a#b", "me@a", "a:b", "[::1", "a%zz")) {
            assertEquals(400, get("Host: $invalid"), invalid)
        }
        for (valid in listOf("localhost", "127.0.0.1:80", "[::1]:8080", "a:", "")) {
            assertEquals(200, get("Host: $valid"), valid)
        }
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2), as above:
     *
     * > to any HTTP/1.1 request message that lacks a Host header field
     *
     * The header is new in HTTP/1.1, so a client that uses HTTP/1.0 may leave it out.
     */
    @Test
    fun `3_2 HTTP 1_0 needs no Host`() = clientTest {
        expect(201, "PUT /a", body = "x")
        assertEquals("x", sendRaw("GET /a HTTP/1.0", "", "").text)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2):
     *
     * > Recipients of an invalid request-line SHOULD respond with either a 400 (Bad Request) error or a 301 (Moved
     * > Permanently) redirect with the request-target properly encoded.
     *
     * A letter outside ASCII has to be encoded, but this client sends it as it is. Nobody can know in which encoding.
     * kdav must not make a file with a name that is only a guess. The others have a `%` without two hexadecimal digits.
     */
    @Test
    fun `3_2 a URL that is not encoded correctly is refused`() = clientTest {
        for (path in listOf("/é", "/a%", "/a%2", "/a%zz")) {
            val answer = sendRaw("PUT $path HTTP/1.1", host, "Content-Length: 1", "", "x")
            assertEquals(400, answer.status, path)
            disconnect()
        }
        assertEquals(listOf("/"), expect(207, "PROPFIND /", "Depth: 1").multiStatus.hrefs)
    }

    /**
     * [Section 3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2):
     *
     * > A recipient SHOULD NOT attempt to autocorrect and then process the request without a redirect, since the
     * > invalid request-line might be deliberately crafted to bypass security filters along the request chain.
     *
     * RFC 3986 does not allow these characters in a path unless they are encoded.
     */
    @Ignore(
        "kdav takes characters that belong to ASCII but not in a URL, such as | and [, for themselves. Browsers send " +
            "some of them like that, because their own standard for URLs does not encode them, and so do a few other " +
            "clients. A 400 would make files with such names unusable there. There is no doubt about what they mean, " +
            "and access is checked for the name of the file and not for the URL, so nothing can get around that.",
    )
    @Test
    fun `3_2 characters that a URL cannot have are refused`() = clientTest {
        for (path in listOf("/a|b", "/[a]", "/a^b")) expect(400, "PUT $path", body = "x")
    }

    /**
     * [Section 6.1](https://www.rfc-editor.org/rfc/rfc9112.html#section-6.1):
     *
     * > A server that receives a request message with a transfer coding it does not understand SHOULD respond with 501
     * > (Not Implemented).
     *
     * The content is said to be compressed for the transfer, and then divided into chunks. The chunks are no problem,
     * but what is in them would be stored compressed.
     */
    @Test
    fun `6_1 a transfer coding that is not known is refused`() = clientTest {
        for (coding in listOf("gzip, chunked", "deflate, chunked")) {
            val answer = sendRaw("PUT /a HTTP/1.1", host, "Transfer-Encoding: $coding", "", "1", "x", "0", "", "")
            assertEquals(501, answer.status, coding)
            disconnect()
        }
        expect(404, "GET /a")
    }

    /**
     * [Section 7](https://www.rfc-editor.org/rfc/rfc9112.html#section-7):
     *
     * > All transfer-coding names are case-insensitive
     *
     * [Section 7.1.1](https://www.rfc-editor.org/rfc/rfc9112.html#section-7.1.1):
     *
     * > A recipient MUST ignore unrecognized chunk extensions.
     *
     * The size of a chunk can be followed by a `;` and more. None of that may get into the file.
     */
    @Test
    fun `7 and 7_1_1 only the content of the chunks is stored`() = clientTest {
        val answer = sendRaw(
            "PUT /a HTTP/1.1", host, "Transfer-Encoding: Chunked", "",
            "5;name=value", "hello", "00A;x;y=\"a;b\"", ", chunked!", "0;last", "", "",
        )
        assertEquals(201, answer.status)
        assertEquals("hello, chunked!", expect(200, "GET /a").text)
    }

    /**
     * [Section 7.1.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-7.1.2):
     *
     * > A recipient MUST NOT merge a received trailer field into the header section unless its corresponding header
     * > field definition explicitly permits and instructs how the trailer field value can be safely merged.
     *
     * After the last chunk there can be more headers. Proxies and filters may not look at these, so they must not have
     * the effect that they have at the start. Here they are a condition that is false, a language for the file, and the
     * size that the client expects.
     */
    @Test
    fun `7_1_2 headers after the content do not count`() = clientTest {
        val answer = sendRaw(
            "PUT /a HTTP/1.1", host, "Transfer-Encoding: chunked", "", "1", "x",
            "0", "If-Match: \"other\"", "Content-Language: en", "Content-Length: 7", "", "",
        )
        assertEquals(201, answer.status)
        assertNull(expect(200, "GET /a")["Content-Language"])
    }

    /**
     * [Section 9.3](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3):
     *
     * > A server MUST read the entire request message body or close the connection after sending its response;
     * > otherwise, the remaining data on a persistent connection would be misinterpreted as the next request.
     *
     * The folder is missing, so kdav knows without the content that the upload fails. The content looks like requests
     * that delete a file. This file must survive, and the next request on the same connection must get its own answer.
     */
    @Test
    fun `9_3 the content of a refused request is not taken for the next one`() = clientTest {
        expect(201, "PUT /a", body = "x")
        val content = "DELETE /a HTTP/1.1\r\n$host\r\n\r\n".repeat(5_000)
        for (headers in listOf(emptyArray(), arrayOf("Transfer-Encoding: chunked"))) {
            expect(409, "PUT /missing/b", *headers, body = content)
            assertEquals("x", expect(200, "GET /a").text)
        }
    }
}
