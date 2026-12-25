package io.bouckaert.kdav.authentication

import java.security.MessageDigest

/** Best first, which is the order to offer them in (RFC 7616 section 3.7). */
internal enum class DigestAlgorithm(val label: String) {
    Sha256("SHA-256"),
    Md5("MD5"),
    ;

    fun hash(text: String): String = MessageDigest.getInstance(label).digest(text.toByteArray()).toHexString()
}
