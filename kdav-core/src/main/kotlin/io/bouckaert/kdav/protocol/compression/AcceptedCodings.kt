package io.bouckaert.kdav.protocol.compression

import io.bouckaert.kdav.compression.Coding

private const val NOT_ENCODED = "identity"

/**
 * What a client can undo, if this is its `Accept-Encoding` [header] (RFC 9110 section 12.5.3). What it likes best comes
 * first, and what kdav likes best among those that are the same to it. Null stands for no compression, which is always
 * there, because it is better than no answer.
 */
internal fun acceptedCodings(header: String?): List<Coding?> {
    val weights = header.orEmpty().split(',').associate { item ->
        val parts = item.split(';').map { it.trim().lowercase() }
        val weight = parts.find { it.startsWith("q=") }?.removePrefix("q=")
        val name = parts.first()
        (Coding.find(name)?.label ?: name) to if (weight == null) 1.0 else weight.toDoubleOrNull() ?: 0.0
    }
    val wanted = Coding.available.associateWith { weights[it.label] ?: weights["*"] ?: 0.0 }.filterValues { it > 0 }
    // Whoever says that they can undo something wants that, unless they say otherwise.
    return (wanted.toList() + (null to (weights[NOT_ENCODED] ?: 0.0))).sortedByDescending { it.second }.map { it.first }
}
