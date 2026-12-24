package io.bouckaert.kdav

import java.security.MessageDigest
import java.text.Normalizer

/** The name that login prompts show. Password hashes include it, so changing it would make them useless. */
internal const val REALM = "kdav"

/** A [user] and how they can log in. */
public class Account(
    public val user: User,
    public val password: PasswordHash,
    public val methods: Set<LoginMethod> = setOf(LoginMethod.Digest),
) {
    init {
        // Both methods put the name in a header, where other characters would need encoding.
        require(Regex("[A-Za-z0-9._@-]+").matches(user.name)) {
            "The user name \"${user.name}\" can only contain letters, digits and . _ @ -"
        }
    }
}

public enum class LoginMethod { Digest, Basic }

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

/** Best first, which is the order to offer them in (RFC 7616 section 3.7). */
internal enum class DigestAlgorithm(val label: String) {
    Sha256("SHA-256"),
    Md5("MD5"),
    ;

    fun hash(text: String): String = MessageDigest.getInstance(label).digest(text.toByteArray()).toHexString()
}
