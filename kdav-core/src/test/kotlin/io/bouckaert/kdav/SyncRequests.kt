package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import kotlin.test.assertEquals

/** The response to a `DAV:sync-collection` report. */
class SyncReport(private val collection: String, root: Element) {
    val result = MultiStatus(root)
    val token: String = root.childElements.single { it.qName == davName("sync-token") }.textContent
    val isTruncated: Boolean = collection in result.hrefs

    /** The members, without the request-URI, which is there only if the result is truncated. */
    val hrefs: List<String> get() = result.hrefs - collection
    val changed: List<String> get() = hrefs.filter { result.status(it) == null }
    val removed: List<String> get() = hrefs.filter { result.status(it) == "HTTP/1.1 404 Not Found" }
}

fun syncBody(token: String?, level: String?, limit: String? = null, properties: String? = "<getetag/>"): String =
    "<sync-collection xmlns='DAV:'>" +
        (if (token == null) "" else "<sync-token>$token</sync-token>") +
        (if (level == null) "" else "<sync-level>$level</sync-level>") +
        (if (limit == null) "" else "<limit><nresults>$limit</nresults></limit>") +
        (if (properties == null) "" else "<prop>$properties</prop>") + "</sync-collection>"

suspend fun WebDavTestScope.requestSync(
    path: String,
    token: String = "",
    level: String = "1",
    limit: Int? = null,
    properties: String = "<getetag/>",
    vararg headers: Pair<String, String>,
): HttpResponse = send("REPORT", path, syncBody(token, level, limit?.toString(), properties)) {
    headers.forEach { (name, value) -> this.headers[name] = value }
}

/** Asks what has changed in the collection at [path], and expects an answer. */
suspend fun WebDavTestScope.sync(
    path: String,
    token: String = "",
    level: String = "1",
    limit: Int? = null,
    properties: String = "<getetag/>",
    vararg headers: Pair<String, String>,
): SyncReport {
    val response = requestSync(path, token, level, limit, properties, *headers)
    assertEquals(HttpStatusCode.MultiStatus, response.status)
    return SyncReport(path, parseXml(response.bodyAsBytes()))
}

/** The `DAV:sync-token` property, or null if it is not defined. */
suspend fun WebDavTestScope.syncToken(path: String): String? =
    propfind(path, body = "<propfind xmlns='DAV:'><prop><sync-token/></prop></propfind>").run {
        value(hrefs.single(), "sync-token")
    }
