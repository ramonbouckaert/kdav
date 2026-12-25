package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.User
import io.bouckaert.kdav.linuxUser
import io.bouckaert.kdav.storage.ResourceStore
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.hours

/** The part of the route that has the path of a resource. */
private const val RESOURCE = "resource"

/**
 * Serves [store] at [path] and everything beneath it. [identify] finds out who sent a request and passes that on,
 * unless it answers the request itself. If they are logged in, they can find out about the Linux users of [users].
 */
internal fun Route.serve(
    path: String,
    store: ResourceStore,
    isSecure: Boolean,
    users: Collection<User>,
    identify: suspend (ApplicationCall, handle: suspend (User?) -> Unit) -> Unit,
) {
    val tree = WebDavTree(store, isSecure, users.map { it.linuxUser }.distinctBy { it.id })
    application.launch {
        while (true) {
            try {
                store.removeExpired()
            } catch (e: Exception) {
                ensureActive() // it can also be that the application is stopping
                application.log.warn("Could not remove what nobody needs any more", e)
            }
            delay(1.hours)
        }
    }
    route("${path.trimEnd('/')}/{$RESOURCE...}") {
        install(dates)
        handle {
            identify(call) { user ->
                tree.answer(call, user, call.parameters.getAll(RESOURCE).orEmpty().filter { it.isNotEmpty() })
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
