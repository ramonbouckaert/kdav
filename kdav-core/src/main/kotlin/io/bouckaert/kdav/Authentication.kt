package io.bouckaert.kdav

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.http.auth.parseAuthorizationHeader
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respond
import java.security.MessageDigest
import java.time.InstantSource
import java.util.Base64

private const val DIGEST = "Digest"
private const val BASIC = "Basic"
private val origin = Regex("^[a-z][a-z0-9+.-]*://[^/?]*", RegexOption.IGNORE_CASE)
private val nonceCount = Regex("[0-9a-fA-F]{8}")

/** Lets users log in with a name and password, by Digest (RFC 7616) or Basic (RFC 7617) authentication. */
public class Authentication(
    accounts: Collection<Account>,
    /**
     * Whether every connection uses HTTPS, perhaps through a proxy. Basic sends the password as it is, so it is
     * neither offered nor accepted otherwise (RFC 4918 section 20.1).
     */
    internal val isSecure: Boolean = false,
    clock: InstantSource = InstantSource.system(),
) {
    private val accounts = accounts.associateBy { it.user.name }
    private val nonces = Nonces(clock)
    internal val users: List<User> = accounts.map { it.user }

    init {
        require(this.accounts.size == accounts.size) { "Two users have the same name" }
    }

    private sealed interface Login {
        class Accepted(val user: User) : Login
        data object Refused : Login

        /** The password is right, but the client has to use a new nonce. */
        data object Stale : Login

        /** The login is for a different URL. */
        data object Misdirected : Login
    }

    /** The user who sent a request. If they are not logged in, this asks them to and returns null. */
    internal suspend fun authenticate(call: ApplicationCall): User? {
        val header = call.request.headers[HttpHeaders.Authorization]
        val credentials = header?.let { runCatching { parseAuthorizationHeader(it) }.getOrNull() }
        val login = when {
            credentials is HttpAuthHeader.Parameterized && credentials.authScheme.equals(DIGEST, ignoreCase = true) ->
                checkDigest(call.request, credentials)
            credentials is HttpAuthHeader.Single && credentials.authScheme.equals(BASIC, ignoreCase = true) ->
                checkBasic(credentials.blob)
            else -> Login.Refused
        }
        if (login is Login.Accepted) return login.user
        if (login == Login.Misdirected) {
            call.respond(HttpStatusCode.BadRequest) // RFC 7616 section 3.4.6
            return null
        }
        // Without the name, because people sometimes type their password there.
        if (header != null && login == Login.Refused) {
            call.application.log.warn("Failed login from {}", call.request.local.remoteAddress)
        }
        challenge(call, isStale = login == Login.Stale)
        call.respond(HttpStatusCode.Unauthorized)
        return null
    }

    private fun challenge(call: ApplicationCall, isStale: Boolean) {
        fun offer(challenge: String) = call.response.header(HttpHeaders.WWWAuthenticate, challenge)

        val digest = accounts.values.filter { LoginMethod.Digest in it.methods }
        for (algorithm in DigestAlgorithm.entries.filter { digest.any { account -> account.password[it] != null } }) {
            val stale = if (isStale) ", stale=true" else ""
            offer(
                "$DIGEST realm=\"$REALM\", qop=\"auth\", nonce=\"${nonces.create()}\", " +
                    "algorithm=${algorithm.label}, charset=UTF-8$stale",
            )
        }
        if (isSecure && accounts.values.any { LoginMethod.Basic in it.methods }) {
            offer("$BASIC realm=\"$REALM\", charset=\"UTF-8\"")
        }
    }

    private fun checkDigest(request: ApplicationRequest, credentials: HttpAuthHeader.Parameterized): Login {
        val label = credentials.parameter("algorithm") ?: "MD5"
        val algorithm = DigestAlgorithm.entries.find { it.label.equals(label, ignoreCase = true) }
        val nonce = credentials.parameter("nonce")
        val count = credentials.parameter("nc")?.takeIf { nonceCount.matches(it) }
        val clientNonce = credentials.parameter("cnonce")
        val uri = credentials.parameter("uri")
        val response = credentials.parameter("response")
        // A client that leaves out qop follows RFC 2069, and its requests could be repeated by anyone.
        if (algorithm == null || nonce == null || count == null || clientNonce == null || uri == null ||
            response == null || credentials.parameter("qop") != "auth" || credentials.parameter("realm") != REALM
        ) {
            return Login.Refused
        }
        val account = accounts[credentials.parameter("username")]?.takeIf { LoginMethod.Digest in it.methods }
        val password = account?.password?.get(algorithm)
        val target = algorithm.hash("${request.httpMethod.value}:$uri")
        // Done even if there is no such user, because otherwise the time taken would show it.
        val expected = algorithm.hash("${password.orEmpty()}:$nonce:$count:$clientNonce:auth:$target")
        return when {
            !isSame(expected, response.lowercase()) || account == null || password == null -> Login.Refused
            uri.replace(origin, "") != request.local.uri.replace(origin, "") -> Login.Misdirected
            !nonces.use(nonce, count.toLong(radix = 16)) -> Login.Stale
            else -> Login.Accepted(account.user)
        }
    }

    private fun checkBasic(credentials: String): Login {
        val text = runCatching { Base64.getDecoder().decode(credentials).decodeToString() }.getOrNull()
        if (!isSecure || text == null || ':' !in text) return Login.Refused
        val name = text.substringBefore(':')
        val account = accounts[name]?.takeIf { LoginMethod.Basic in it.methods }
        val hash = PasswordHash.of(name, text.substringAfter(':')).sha256
        val isCorrect = isSame(account?.password?.sha256.orEmpty(), hash)
        return if (account != null && isCorrect) Login.Accepted(account.user) else Login.Refused
    }

    /** Takes the same time wherever the difference is. */
    private fun isSame(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
