package io.bouckaert.kdav.fuse.client

import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/** Proves that we know the [password] without sending it (RFC 7616), for as long as the server takes its nonce. */
internal class DigestLogin(
    private val user: String,
    password: String,
    private val algorithm: DigestAlgorithm,
    challenge: Challenge,
    private val clientNonce: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHexString(),
) {
    // A header can have only ASCII.
    private val name =
        if (user.all { it in ' '..'~' }) "username=" + quoted(user) else "username*=UTF-8''" + encoded(user)
    private val realm = challenge["realm"].orEmpty()
    private val nonce = challenge["nonce"].orEmpty()
    private val opaque = challenge["opaque"]
    private val secret = algorithm.hash("$user:$realm:$password")
    private val count = AtomicInteger()

    fun authorize(method: String, target: String): String {
        val number = count.incrementAndGet().toHexString()
        val request = algorithm.hash("$method:$target")
        val response = algorithm.hash("$secret:$nonce:$number:$clientNonce:auth:$request")
        return buildString {
            append("Digest ").append(name)
            append(", realm=").append(quoted(realm))
            append(", nonce=").append(quoted(nonce))
            append(", uri=").append(quoted(target))
            append(", algorithm=").append(algorithm.label)
            append(", qop=auth, nc=").append(number)
            append(", cnonce=\"").append(clientNonce)
            append("\", response=\"").append(response).append('"')
            if (opaque != null) append(", opaque=").append(quoted(opaque))
        }
    }

    private fun encoded(text: String) =
        URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20").replace("*", "%2A")

    private fun quoted(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
