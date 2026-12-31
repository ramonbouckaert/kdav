package io.bouckaert.kdav.authentication

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.LoginMethod
import io.ktor.http.HttpHeaders
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.httpMethod
import java.time.InstantSource

/** RFC 7616. The client proves that it knows the password without sending it. */
internal class DigestScheme(accounts: Collection<Account>, clock: InstantSource) : AuthenticationScheme {
    private val accounts = accounts.filter { LoginMethod.Digest in it.methods }.associateBy { it.user.name }
    private val nonces = Nonces(clock)

    override fun challenges(accounts: Collection<Account>, isStale: Boolean): List<String> {
        val passwords = accounts.filter { LoginMethod.Digest in it.methods }.map { it.password }
        val stale = if (isStale) ", stale=true" else ""
        return DigestAlgorithm.entries.filter { passwords.any { password -> password[it] != null } }.map { algorithm ->
            "$NAME realm=\"$REALM\", qop=\"auth\", nonce=\"${nonces.create()}\", " +
                "algorithm=${algorithm.label}, charset=UTF-8$stale"
        }
    }

    override fun check(request: ApplicationRequest, credentials: HttpAuthHeader): Login? {
        if (credentials !is HttpAuthHeader.Parameterized) return null
        return if (credentials.authScheme.equals(NAME, ignoreCase = true)) login(request, credentials) else null
    }

    private fun login(request: ApplicationRequest, credentials: HttpAuthHeader.Parameterized): Login {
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
        val account = accounts[credentials.parameter("username")]
            ?.takeIf { it.allowsProgram(request.headers[HttpHeaders.UserAgent]) }
        val password = account?.password?.get(algorithm)
        val target = algorithm.hash("${request.httpMethod.value}:$uri")
        // Done even if there is no such user, because otherwise the time taken would show it.
        val expected = algorithm.hash("${password.orEmpty()}:$nonce:$count:$clientNonce:auth:$target")
        return when {
            !isSameSecret(expected, response.lowercase()) || account == null || password == null -> Login.Refused
            uri.replace(origin, "") != request.local.uri.replace(origin, "") -> Login.Misdirected
            !nonces.use(nonce, count.toLong(radix = 16)) -> Login.Stale
            else -> Login.Accepted(account.user)
        }
    }

    private companion object {
        const val NAME = "Digest"
        val origin = Regex("^[a-z][a-z0-9+.-]*://[^/?]*", RegexOption.IGNORE_CASE)
        val nonceCount = Regex("[0-9a-fA-F]{8}")
    }
}
