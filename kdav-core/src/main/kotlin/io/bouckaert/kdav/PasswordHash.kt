package io.bouckaert.kdav

import io.bouckaert.kdav.authentication.DigestAlgorithm
import io.bouckaert.kdav.authentication.REALM
import java.text.Normalizer

/**
 * A password in the form that Digest needs: hashed together with the user's name and the realm. These hashes are
 * as secret as the password, because they are enough to log in with. [md5] can be null, to refuse clients that
 * support nothing better.
 */
public class PasswordHash(public val sha256: String, public val md5: String?) {
    init {
        require(Regex("[0-9a-f]{64}").matches(sha256)) { "A SHA-256 hash is 64 characters, 0-9 and a-f" }
        require(md5 == null || Regex("[0-9a-f]{32}").matches(md5)) { "An MD5 hash is 32 characters, 0-9 and a-f" }
    }

    internal operator fun get(algorithm: DigestAlgorithm): String? = when (algorithm) {
        DigestAlgorithm.Sha256 -> sha256
        DigestAlgorithm.Md5 -> md5
    }

    public companion object {
        public fun of(user: String, password: String): PasswordHash {
            // The form of Unicode that clients use too (RFC 7616 section 4).
            val secret = Normalizer.normalize("$user:$REALM:$password", Normalizer.Form.NFC)
            return PasswordHash(DigestAlgorithm.Sha256.hash(secret), DigestAlgorithm.Md5.hash(secret))
        }
    }
}
