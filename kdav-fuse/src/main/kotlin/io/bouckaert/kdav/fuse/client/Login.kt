package io.bouckaert.kdav.fuse.client

import java.text.Normalizer
import java.util.Base64

/**
 * Logs [user] in, in the best way that the server offers. If the connection [isSecure], nobody can listen, and only
 * then may the password itself be sent.
 */
internal class Login(user: String, password: String, private val isSecure: Boolean) {
    // The same letter can be typed in two ways, and servers know only this one (RFC 7616 section 4).
    private val user = Normalizer.normalize(user, Normalizer.Form.NFC)
    private val password = Normalizer.normalize(password, Normalizer.Form.NFC)

    /** Makes the header for a request. Null as long as the server has not said what it wants. */
    @Volatile
    private var scheme: ((method: String, target: String) -> String)? = null

    /** The server would take what is after a colon in the name for the password (RFC 7617 section 2). */
    private val canUseBasic get() = ':' !in user && (user + password).none { it.isISOControl() }

    /** The `Authorization` header for a request, or null if it should be sent without. */
    fun authorize(method: String, target: String): String? = scheme?.invoke(method, target)

    /**
     * Learns how to log in from the [challenges] with which the server has refused a request. That had a login if
     * [hadLogin]. Returns whether it makes sense to send the request again.
     */
    fun learn(challenges: List<Challenge>, hadLogin: Boolean): Boolean {
        for (algorithm in DigestAlgorithm.entries) {
            val challenge = challenges.find { algorithm.isFor(it) } ?: continue
            // A nonce can be used only for so long. If that is not the reason, the password is wrong.
            if (hadLogin && !challenge["stale"].equals("true", ignoreCase = true)) return false
            scheme = DigestLogin(user, password, algorithm, challenge)::authorize
            return true
        }
        if (hadLogin || !isSecure || !canUseBasic || challenges.none { it.isFor("Basic") }) return false
        val basic = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())
        scheme = { _, _ -> basic }
        return true
    }
}
