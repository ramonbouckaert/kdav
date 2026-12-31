package io.bouckaert.kdav.authentication

import io.bouckaert.kdav.Account
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.server.request.ApplicationRequest

/** One of the ways that HTTP has to log in. */
internal interface AuthenticationScheme {
    /**
     * What to send to a client that has to log in, as the values of `WWW-Authenticate` headers. Empty if none of the
     * [accounts] can log in this way. With [isStale], the client only has to use a new nonce.
     */
    fun challenges(accounts: Collection<Account>, isStale: Boolean): List<String>

    /** Checks the [credentials] in a [request]. Null if they are for another scheme. */
    fun check(request: ApplicationRequest, credentials: HttpAuthHeader): Login?
}
