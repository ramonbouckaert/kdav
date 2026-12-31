package io.bouckaert.kdav.authentication

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.LoginMethod
import io.bouckaert.kdav.PasswordHash
import io.ktor.http.HttpHeaders
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.server.request.ApplicationRequest
import java.util.Base64

/**
 * RFC 7617. This sends the password as it is, so it is neither offered nor accepted unless every connection [isSecure]
 * (RFC 4918 section 20.1).
 */
internal class BasicScheme(accounts: Collection<Account>, private val isSecure: Boolean) : AuthenticationScheme {
    private val accounts = accounts.filter { LoginMethod.Basic in it.methods }.associateBy { it.user.name }

    override fun challenges(accounts: Collection<Account>, isStale: Boolean): List<String> {
        val isOffered = isSecure && accounts.any { LoginMethod.Basic in it.methods }
        return if (isOffered) listOf("$NAME realm=\"$REALM\", charset=\"UTF-8\"") else emptyList()
    }

    override fun check(request: ApplicationRequest, credentials: HttpAuthHeader): Login? {
        if (credentials !is HttpAuthHeader.Single) return null
        return if (credentials.authScheme.equals(NAME, ignoreCase = true)) login(request, credentials.blob) else null
    }

    private fun login(request: ApplicationRequest, credentials: String): Login {
        val text = runCatching { Base64.getDecoder().decode(credentials).decodeToString() }.getOrNull()
        if (!isSecure || text == null || ':' !in text) return Login.Refused
        val name = text.substringBefore(':')
        val account = accounts[name]?.takeIf { it.allowsProgram(request.headers[HttpHeaders.UserAgent]) }
        val hash = PasswordHash.of(name, text.substringAfter(':')).sha256
        val isCorrect = isSameSecret(account?.password?.sha256.orEmpty(), hash)
        return if (account != null && isCorrect) Login.Accepted(account.user) else Login.Refused
    }

    private companion object {
        const val NAME = "Basic"
    }
}
