package io.bouckaert.kdav

import io.ktor.client.statement.HttpResponse
import java.security.MessageDigest

/** The client's part in Digest, written from RFC 7616 without using any of kdav's own code. */
class DigestClient(private val user: String, private val password: String, private val algorithm: String = "SHA-256") {
    /** The parameters of the server's offer to use [algorithm]. */
    fun challenge(response: HttpResponse): Map<String, String> =
        challenge(response.headers.getAll("WWW-Authenticate").orEmpty())

    /** The same, from the values of the `WWW-Authenticate` headers. */
    fun challenge(offers: List<String>): Map<String, String> = offers
        .filter { it.startsWith("Digest ") }
        .map { offer -> parameter.findAll(offer).associate { it.groupValues[1] to it.groupValues[2] } }
        .first { it["algorithm"] == algorithm }

    /** An Authorization header, with some parameters replaced by [changes], or left out if those are null. */
    fun authorization(
        challenge: Map<String, String>,
        method: String,
        uri: String,
        count: Int = 1,
        changes: Map<String, String?> = emptyMap(),
    ): String {
        val nonce = challenge.getValue("nonce")
        val nc = "%08x".format(count)
        val a1 = hash("$user:${challenge.getValue("realm")}:$password")
        val response = hash("$a1:$nonce:$nc:client:auth:${hash("$method:$uri")}")
        val quoted = mapOf(
            "username" to user,
            "realm" to challenge.getValue("realm"),
            "nonce" to nonce,
            "uri" to uri,
            "cnonce" to "client",
            "response" to response,
        ).mapValues { "\"${it.value}\"" }
        val parameters = quoted + mapOf("algorithm" to algorithm, "qop" to "auth", "nc" to nc) + changes
        return "Digest " + parameters.filterValues { it != null }.map { (name, value) -> "$name=$value" }.joinToString()
    }

    private fun hash(text: String) =
        MessageDigest.getInstance(algorithm).digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        val parameter = Regex("""([\w-]+)="?([^",]*)"?""")
    }
}
