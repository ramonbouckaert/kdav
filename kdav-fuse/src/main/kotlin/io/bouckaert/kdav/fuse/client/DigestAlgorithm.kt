package io.bouckaert.kdav.fuse.client

import java.security.MessageDigest

/** Best first (RFC 7616 section 3.7). */
internal enum class DigestAlgorithm(val label: String) {
    Sha256("SHA-256"),
    Md5("MD5"),
    ;

    /** Whether the [challenge] can be answered with this. */
    fun isFor(challenge: Challenge): Boolean =
        challenge.isFor("Digest") && challenge["nonce"] != null && challenge["realm"] != null &&
            (challenge["algorithm"] ?: Md5.label).equals(label, ignoreCase = true) &&
            challenge["qop"].orEmpty().split(',').any { it.trim() == "auth" }

    fun hash(text: String): String = MessageDigest.getInstance(label).digest(text.toByteArray()).toHexString()
}
