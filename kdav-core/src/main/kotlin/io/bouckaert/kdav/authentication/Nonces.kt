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
 * one until somebody has logged in with it, so that nobody else can fill up the memory. No more than [capacity] are
 * remembered at a time, so that even those who are logged in cannot: the oldest is forgotten, and whoever had it
 * gets a new one as if it were too old. So does whoever has one from before that and has not used it yet, because
 * nothing is left that tells the two apart.
 */
internal class Nonces(private val clock: InstantSource, private val capacity: Int = MAX_NONCES) {
    private val random = SecureRandom()
    private val key = SecretKeySpec(ByteArray(KEY_SIZE).also { random.nextBytes(it) }, "HmacSHA256")

    private class Use(val created: Instant, val expires: Instant) {
        val counts = BitSet()
    }

    /** Nonces that have been used, oldest first. */
    private val used = LinkedHashMap<String, Use>()

    /** When the newest of the nonces was made that were forgotten before they were too old. */
    private var newestForgotten = Instant.MIN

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
        val created = Instant.ofEpochMilli(ByteBuffer.wrap(content).getLong())
        if (now >= created + lifetime) return false

        synchronized(used) {
            val entries = used.values.iterator()
            while (entries.hasNext() && entries.next().expires <= now) entries.remove()
            if (nonce !in used && created <= newestForgotten) return false // it may have been used with this count
            val counts = used.getOrPut(nonce) { Use(created, now + lifetime) }.counts
            val isNew = !counts[count.toInt()]
            counts.set(count.toInt())
            // A flood of logins, each with its own nonce at a high count, would otherwise keep a bit set for each.
            while (used.size > capacity) {
                newestForgotten = maxOf(newestForgotten, used.values.first().created)
                used.remove(used.keys.first())
            }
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

        /** Limits how many nonces are remembered at once, so there is a bound on their memory in all. */
        const val MAX_NONCES = 10_000

        /** Clients get a new nonce without asking for the password again. */
        val lifetime: Duration = Duration.ofHours(1)
    }
}
