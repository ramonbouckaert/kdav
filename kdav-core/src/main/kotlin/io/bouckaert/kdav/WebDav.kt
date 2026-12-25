package io.bouckaert.kdav

import io.bouckaert.kdav.protocol.serve
import io.bouckaert.kdav.storage.ResourceStore
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route

/**
 * Serves [store] as a WebDAV tree at [path] and everything beneath it. If the application has its own way to
 * log in, [user] says who sent a request, and null means that nobody is logged in. [isSecure] says that every
 * client uses HTTPS, even if a proxy handles that and the application cannot tell. Everyone who is logged in can find
 * out the names and groups of the Linux users of [users], which lets them give each other access.
 */
public fun Route.webDav(
    store: ResourceStore,
    path: String = "/",
    isSecure: Boolean = false,
    users: Collection<User> = emptyList(),
    user: (ApplicationCall) -> User? = { null },
) {
    serve(path, store, isSecure, users) { call, handle -> handle(user(call)) }
}

/**
 * Serves [store] as a WebDAV tree at [path] and everything beneath it, to users who log in. They can find out the names
 * and groups of each other's Linux users.
 */
public fun Route.webDav(store: ResourceStore, authentication: Authentication, path: String = "/") {
    serve(path, store, authentication.isSecure, authentication.users) { call, handle ->
        authentication.authenticate(call)?.let { handle(it) }
    }
}
