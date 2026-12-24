package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourceStore
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.route

/**
 * Serves [store] as a WebDAV tree at [path] and everything beneath it. If the application has its own way to
 * log in, [user] says who sent a request, and null means that nobody is logged in.
 */
public fun Route.webDav(store: ResourceStore, path: String = "/", user: (ApplicationCall) -> User? = { null }) {
    serve(path, store) { call, handle -> handle(user(call)) }
}

/** Serves [store] as a WebDAV tree at [path] and everything beneath it, to users who log in. */
public fun Route.webDav(store: ResourceStore, authentication: Authentication, path: String = "/") {
    serve(path, store) { call, handle -> authentication.authenticate(call)?.let { handle(it) } }
}

private fun Route.serve(
    path: String,
    store: ResourceStore,
    identify: suspend (ApplicationCall, handle: suspend (User?) -> Unit) -> Unit,
) {
    route("${path.trimEnd('/')}/{$RESOURCE_PARAMETER...}") {
        handle {
            identify(call) { user ->
                WebDavHandler(if (user == null) store else store.actingAs(user), user).handle(call)
            }
        }
    }
}

internal const val RESOURCE_PARAMETER = "resource"
