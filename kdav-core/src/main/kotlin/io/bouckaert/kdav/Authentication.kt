package io.bouckaert.kdav

import io.bouckaert.kdav.authentication.AuthenticationScheme
import io.bouckaert.kdav.authentication.BasicScheme
import io.bouckaert.kdav.authentication.DigestScheme
import io.bouckaert.kdav.authentication.Login
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.auth.parseAuthorizationHeader
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.plugins.origin
import io.ktor.server.response.header
import io.ktor.server.response.respond
import java.time.InstantSource

/** Lets users log in with a name and password, by Digest (RFC 7616) or Basic (RFC 7617) authentication. */
public class Authentication(
    private val accounts: Collection<Account>,
    /**
     * Whether every connection uses HTTPS, perhaps through a proxy. Basic sends the password as it is, so it is
     * neither offered nor accepted otherwise (RFC 4918 section 20.1).
     */
    internal val isSecure: Boolean = false,
    clock: InstantSource = InstantSource.system(),
) {
    internal val users: List<User> = accounts.map { it.user }

    /** Best first, which is the order to offer them in. */
    private val schemes: List<AuthenticationScheme> =
        listOf(DigestScheme(accounts, clock), BasicScheme(accounts, isSecure))

    init {
        require(users.distinctBy { it.name }.size == users.size) { "Two users have the same name" }
    }

    /** The user who sent a request. If they are not logged in, this asks them to and returns null. */
    internal suspend fun authenticate(call: ApplicationCall): User? {
        val header = call.request.headers[HttpHeaders.Authorization]
        val credentials = header?.let { runCatching { parseAuthorizationHeader(it) }.getOrNull() }
        val login = credentials?.let { schemes.firstNotNullOfOrNull { scheme -> scheme.check(call.request, it) } }
            ?: Login.Refused
        if (login is Login.Accepted) return login.user
        if (login == Login.Misdirected) {
            call.respond(HttpStatusCode.BadRequest) // RFC 7616 section 3.4.6
            return null
        }
        // Without the name, because people sometimes type their password there.
        if (header != null && login == Login.Refused) {
            call.application.log.warn("Failed login from {}", call.request.origin.remoteAddress)
        }
        for (challenge in challenges(call.request.headers[HttpHeaders.UserAgent], isStale = login == Login.Stale)) {
            call.response.header(HttpHeaders.WWWAuthenticate, challenge)
        }
        call.respond(HttpStatusCode.Unauthorized)
        return null
    }

    /** The ways to log in for whoever uses the program [userAgent], or all if nobody has said that they use it. */
    private fun challenges(userAgent: String?, isStale: Boolean): List<String> {
        fun offers(accounts: Collection<Account>) = schemes.flatMap { it.challenges(accounts, isStale) }

        // Anybody can send this, and an expression can take very long for a text that is made for that.
        val program = userAgent?.take(MAX_USER_AGENT)
        val itsUsers = accounts.filter { program != null && it.userAgent?.matches(program) == true }
        // It can be empty if these users have only Basic and that is not secure. A 401 must offer something.
        return offers(itsUsers).ifEmpty { offers(accounts) }
    }

    private companion object {
        /** How many characters of a `User-Agent` count. */
        const val MAX_USER_AGENT = 1000
    }
}
