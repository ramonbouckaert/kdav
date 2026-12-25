package io.bouckaert.kdav.authentication

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.util.Base64
import java.util.BitSet
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The server's part in Digest: a nonce is a value that a login is only valid with. Nothing is remembered about
 * one until somebody has logged in with it, so that nobody else can fill up the memory.
 */
internal class Nonces(private val clock: InstantSource) {
    private val random = SecureRandom()
    private val key = SecretKeySpec(ByteArray(KEY_SIZE).also { random.nextBytes(it) }, "HmacSHA256")

    private class Use(val expires: Instant) {
        val counts = BitSet()
    }

    /** Nonces that have been used, oldest first. */
    private val used = LinkedHashMap<String, Use>()

    fun create(): String {
        val content = ByteBuffer.allocate(CONTENT_SIZE).putLong(clock.millis()).putLong(random.nextLong()).array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(content + sign(content))
    }

    /**
     * Whether a login with [nonce] is valid. It is not if the nonce is too old, or from before a restart, or if it
     * has been used with [count] before, because then somebody may be repeating a request that they overheard.
     */
    fun use(nonce: String, count: Long): Boolean {
        val bytes = runCatching { Base64.getUrlDecoder().decode(nonce) }.getOrNull() ?: return false
        if (bytes.size <= CONTENT_SIZE || count !in 1..MAX_COUNT) return false
        val content = bytes.copyOf(CONTENT_SIZE)
        if (!MessageDigest.isEqual(sign(content), bytes.copyOfRange(CONTENT_SIZE, bytes.size))) return false
        val now = clock.instant()
        if (now >= Instant.ofEpochMilli(ByteBuffer.wrap(content).getLong()) + lifetime) return false

        synchronized(used) {
            val entries = used.values.iterator()
            while (entries.hasNext() && entries.next().expires <= now) entries.remove()
            val counts = used.getOrPut(nonce) { Use(now + lifetime) }.counts
            val isNew = !counts[count.toInt()]
            counts.set(count.toInt())
            return isNew
        }
    }

    private fun sign(content: ByteArray): ByteArray = Mac.getInstance(key.algorithm).run {
        init(key)
        doFinal(content)
    }

    private companion object {
        const val KEY_SIZE = 32
        const val CONTENT_SIZE = 2 * Long.SIZE_BYTES

        /** Limits the memory that one nonce can take. After this many requests a client gets a new one. */
        const val MAX_COUNT = 65_535L

        /** Clients get a new nonce without asking for the password again. */
        val lifetime: Duration = Duration.ofHours(1)
    }
}
