package io.bouckaert.kdav.fuse.client

import java.net.http.HttpHeaders

/** All that the fields with this [name] list, whether in one or in several of them (RFC 9110 section 5.6.1). */
internal fun HttpHeaders.list(name: String): List<String> =
    allValues(name).flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }

/** What a body is compressed with. Servers should not say that it is not, but some do (RFC 9110 section 12.5.3). */
internal val HttpHeaders.codings: List<String>
    get() = list("Content-Encoding").filter { !it.equals(ServerCodings.NOT_ENCODED, ignoreCase = true) }
