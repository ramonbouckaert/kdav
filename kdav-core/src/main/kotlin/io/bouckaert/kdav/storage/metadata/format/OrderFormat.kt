package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.storage.metadata.record.RecordedOrder
import io.bouckaert.kdav.uri.isOrderingType
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart

/** Plain text, with the type on the first line and then a name on each. */
internal object OrderFormat : Format<RecordedOrder> {
    override fun write(value: RecordedOrder): ByteArray =
        (listOf(value.type) + value.names.map { it.replace("%", "%25").replace("\n", "%0A") })
            .joinToString("\n").toByteArray()

    override fun read(content: ByteArray): RecordedOrder? {
        val lines = content.decodeToString().split('\n').filter { it.isNotEmpty() }
        val type = lines.firstOrNull()?.takeIf { isOrderingType(it) } ?: return null
        return RecordedOrder(type, lines.drop(1).mapNotNull { decode(it) })
    }

    private fun decode(name: String): String? = try {
        name.decodeURLPart()
    } catch (_: URLDecodeException) {
        null
    }
}
