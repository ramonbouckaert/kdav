package io.bouckaert.kdav.protocol.http

import io.ktor.http.HttpMethod

internal val PROPFIND = HttpMethod("PROPFIND")
internal val PROPPATCH = HttpMethod("PROPPATCH")
internal val COPY = HttpMethod("COPY")
internal val MOVE = HttpMethod("MOVE")
internal val MKCOL = HttpMethod("MKCOL")
internal val LOCK = HttpMethod("LOCK")
internal val UNLOCK = HttpMethod("UNLOCK")
internal val BIND = HttpMethod("BIND")
internal val UNBIND = HttpMethod("UNBIND")
internal val REBIND = HttpMethod("REBIND")
internal val MKREDIRECTREF = HttpMethod("MKREDIRECTREF")
internal val UPDATEREDIRECTREF = HttpMethod("UPDATEREDIRECTREF")
internal val ORDERPATCH = HttpMethod("ORDERPATCH")
internal val REPORT = HttpMethod("REPORT")
internal val SEARCH = HttpMethod("SEARCH")
internal val ACL = HttpMethod("ACL")

/** The ones that change nothing. */
internal val readMethods = setOf(HttpMethod.Options, HttpMethod.Get, HttpMethod.Head, PROPFIND, REPORT, SEARCH)
