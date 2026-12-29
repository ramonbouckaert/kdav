package io.bouckaert.kdav.server

/** Requests of the users that [server] has. All of them have the same password. */
abstract class LinuxUsers internal constructor(private val server: LinuxServer) {
    internal fun send(
        user: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) = server.send(method, path, user, "secret", *headers, body = body)

    internal fun status(
        user: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) = send(user, method, path, *headers, body = body).statusCode()
}
