package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.Redirect

private const val PERMANENT = "permanent"
private const val TEMPORARY = "temporary"

/** Plain text that is easy to write by hand, like `temporary https://example.com/`. */
internal fun redirectAttribute(redirect: Redirect): ByteArray =
    "${if (redirect.isPermanent) PERMANENT else TEMPORARY} ${redirect.target}".toByteArray()

/** Null if this is not a redirect that kdav understands. */
internal fun parseRedirectAttribute(content: ByteArray): Redirect? {
    val text = content.decodeToString().trimEnd('\n')
    val (lifetime, target) = text.split(' ', limit = 2).takeIf { it.size == 2 } ?: return null
    if (lifetime != PERMANENT && lifetime != TEMPORARY) return null
    return try {
        Redirect(target, lifetime == PERMANENT)
    } catch (_: IllegalArgumentException) {
        null
    }
}
