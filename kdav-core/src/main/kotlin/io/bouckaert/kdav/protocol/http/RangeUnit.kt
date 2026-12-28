package io.bouckaert.kdav.protocol.http

import io.bouckaert.kdav.compression.Coding

/**
 * What the numbers in a `Range` header count (RFC 9110 section 14.1). The units of kdav count the bytes of the file
 * like the usual one, but then the part can be sent compressed with the [coding]. The answer says whether it is.
 */
internal class RangeUnit private constructor(val name: String, val coding: Coding?) {
    companion object {
        val bytes = RangeUnit("bytes", coding = null)

        /** The usual one comes first, for clients that look at no other. */
        val all: List<RangeUnit> = listOf(bytes) + Coding.available.map { RangeUnit(it.rangeUnit, it) }

        /** The one of a `Range` [header], or null if kdav does not have that. */
        fun of(header: String): RangeUnit? =
            all.find { it.name.equals(header.substringBefore('='), ignoreCase = true) }
    }
}
