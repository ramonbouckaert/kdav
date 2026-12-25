package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.storage.Redirect

/** Plain text that is easy to write by hand, like `temporary https://example.com/`. */
internal object RedirectFormat : Format<Redirect> {
    private const val PERMANENT = "permanent"
    private const val TEMPORARY = "temporary"

    override fun write(value: Redirect): ByteArray =
        "${if (value.isPermanent) PERMANENT else TEMPORARY} ${value.target}".toByteArray()

    override fun read(content: ByteArray): Redirect? {
        val text = content.decodeToString().trimEnd('\n')
        val (lifetime, target) = text.split(' ', limit = 2).takeIf { it.size == 2 } ?: return null
        if (lifetime != PERMANENT && lifetime != TEMPORARY) return null
        return try {
            Redirect(target, lifetime == PERMANENT)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
