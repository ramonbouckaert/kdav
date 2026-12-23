package io.bouckaert.kdav

import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.namespace.QName
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A server over an empty directory on the ZFS test dataset. */
class WebDavTestScope(val client: HttpClient, val directory: Path) {
    suspend fun send(
        method: String,
        path: String,
        body: Any? = null,
        configure: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse = client.request(path) {
        this.method = HttpMethod(method)
        if (body != null) setBody(body)
        configure()
    }

    suspend fun propfind(path: String, depth: String? = "0", body: String? = null): MultiStatus {
        return multiStatus(send("PROPFIND", path, body) { if (depth != null) headers["Depth"] = depth })
    }

    suspend fun proppatch(path: String, body: String): MultiStatus = multiStatus(send("PROPPATCH", path, body))

    /** A COPY or MOVE. */
    suspend fun transfer(
        method: String,
        path: String,
        destination: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse = send(method, path) {
        this.headers["Destination"] = destination
        for ((name, value) in headers) this.headers[name] = value
    }

    suspend fun text(path: String): String = send("GET", path).bodyAsText()

    suspend fun isMapped(path: String): Boolean = send("PROPFIND", path).status == HttpStatusCode.MultiStatus

    suspend fun multiStatus(response: HttpResponse): MultiStatus {
        assertEquals(HttpStatusCode.MultiStatus, response.status)
        return MultiStatus(parseXml(response.bodyAsBytes()))
    }
}

class MultiStatus(root: Element) {
    init {
        assertEquals(QName("DAV:", "multistatus"), root.qName)
    }

    private val responses = root.childElements.filter { it.qName == dav("response") }
    val hrefs: List<String> = responses.map { it.child(dav("href"))!!.textContent }

    private fun response(href: String) =
        assertNotNull(responses.find { it.child(dav("href"))!!.textContent == href }, "no response for $href in $hrefs")

    /** The status of a response that has no properties. */
    fun status(href: String): String? = response(href).child(dav("status"))?.textContent

    private fun propstats(href: String, status: Int) =
        response(href).childElements.filter { it.qName == dav("propstat") }
            .filter { it.child(dav("status"))!!.textContent.startsWith("HTTP/1.1 $status ") }

    /** The precondition code reported for properties with [status]. */
    fun condition(href: String, status: Int): QName? =
        propstats(href, status).single().child(dav("error"))?.childElements?.single()?.qName

    /** Property elements reported with [status]. */
    fun properties(href: String, status: Int = 200): Map<QName, Element> =
        propstats(href, status)
            .flatMap { it.child(dav("prop"))!!.childElements }
            .also { all -> assertEquals(all.size, all.distinctBy { it.qName }.size, "a property is repeated") }
            .associateBy { it.qName }

    fun value(href: String, name: String): String? = properties(href)[dav(name)]?.textContent
}

fun davName(name: String) = QName("DAV:", name)

/** Where storage tests run. It must be on ZFS: the tests fail rather than skip without it. */
fun createTestDirectory(): Path {
    val base = Path.of(System.getenv("KDAV_TEST_ROOT") ?: "/kdavtest")
    check(Files.isWritable(base)) {
        "Storage tests need a writable directory on ZFS. Set KDAV_TEST_ROOT; $base is not usable"
    }
    return Files.createTempDirectory(base, "test-")
}

fun webDavTest(mount: String = "/", test: suspend WebDavTestScope.() -> Unit) {
    val directory = createTestDirectory()
    try {
        testApplication {
            routing { webDav(ZfsStore(directory), mount) }
            WebDavTestScope(createClient { followRedirects = false; expectSuccess = false }, directory).test()
        }
    } finally {
        directory.toFile().walkBottomUp().filter { it.isDirectory }.forEach { it.setWritable(true) }
        directory.toFile().deleteRecursively()
    }
}
