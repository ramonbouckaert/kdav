package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourceStore
import io.ktor.server.routing.Route
import io.ktor.server.routing.route

/** Serves [store] as a WebDAV tree at [path] and everything beneath it. */
public fun Route.webDav(store: ResourceStore, path: String = "/") {
    val handler = WebDavHandler(store)
    route("${path.trimEnd('/')}/{$RESOURCE_PARAMETER...}") {
        handle { handler.handle(call) }
    }
}

internal const val RESOURCE_PARAMETER = "resource"
