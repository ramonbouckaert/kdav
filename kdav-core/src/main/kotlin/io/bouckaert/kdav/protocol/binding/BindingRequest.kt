package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.url.Target
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart

/** The body of a BIND, UNBIND or REBIND (RFC 5842), whose root is the `DAV:` element [method]. */
internal class BindingRequest(body: ByteArray, method: String) {
    private val root = parseXml(body, method)
    private val segment = text("segment")

    /** The resource to bind. */
    val href: String get() = text("href")

    /** The path in [collection] that the segment names, or null if nothing can have that name. */
    fun member(collection: Target): Target? = try {
        collection.member(segment.decodeURLPart())
    } catch (_: URLDecodeException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun text(name: String) = root.required(name).textContent.trim()
}
