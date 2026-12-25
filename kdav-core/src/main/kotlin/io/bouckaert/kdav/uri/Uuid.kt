package io.bouckaert.kdav.uri

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** The version 5 UUID for [name] in [namespace] (RFC 9562 section 5.5). */
internal fun uuid(namespace: UUID, name: ByteArray): UUID {
    val hash = MessageDigest.getInstance("SHA-1").run {
        update(
            ByteBuffer.allocate(2 * Long.SIZE_BYTES)
                .putLong(namespace.mostSignificantBits)
                .putLong(namespace.leastSignificantBits)
                .array(),
        )
        ByteBuffer.wrap(digest(name))
    }
    val version = hash.getLong() and 0xF000L.inv() or 0x5000L
    val variant = hash.getLong() and (-1L ushr 2) or Long.MIN_VALUE
    return UUID(version, variant)
}
