package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.ktor.http.HttpHeaders
import io.ktor.http.toHttpDate
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.log
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.route
import io.ktor.util.date.GMTDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.hours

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

private fun Route.serve(
    path: String,
    store: ResourceStore,
    isSecure: Boolean,
    users: Collection<User>,
    identify: suspend (ApplicationCall, handle: suspend (User?) -> Unit) -> Unit,
) {
    val known = users.map { it.linuxUser }.distinctBy { it.id }
    application.launch {
        while (true) {
            try {
                store.removeExpired()
            } catch (e: StoreException) {
                application.log.warn("Could not remove what is kept for sync tokens", e)
            }
            delay(1.hours)
        }
    }
    route("${path.trimEnd('/')}/{$RESOURCE_PARAMETER...}") {
        install(dates)
        handle {
            identify(call) { user ->
                WebDavHandler(if (user == null) store else store.actingAs(user), user, isSecure, known).handle(call)
            }
        }
    }
}

/** Every answer needs its date (RFC 9110 section 6.6.1). Ktor's DefaultHeaders plugin may have added that already. */
private val dates = createRouteScopedPlugin("WebDavDates") {
    onCallRespond { call ->
        if (call.response.headers[HttpHeaders.Date] == null) {
            call.response.header(HttpHeaders.Date, GMTDate().toHttpDate())
        }
    }
}

internal const val RESOURCE_PARAMETER = "resource"
