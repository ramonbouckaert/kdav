package io.bouckaert.kdav.protocol.compression

import io.bouckaert.kdav.compression.Coding

/**
 * The entity tag for the same content after compressing it with this [coding]. It has to be another one, or somebody
 * could put a part of the one after a part of the other (RFC 9110 section 8.8.3.3). Apache writes it like this too, so
 * some clients know what it means.
 */
internal fun String.withCoding(coding: Coding?): String =
    if (coding == null) this else "${removeSuffix("\"")}-${coding.label}\""

/** This entity tag, and those for the same content after compressing it. */
internal val String.withAnyCoding: Set<String> get() = Coding.entries.map { withCoding(it) }.toSet() + this
