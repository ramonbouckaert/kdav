package io.bouckaert.kdav.protocol.search.condition

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.property.value.Scalar
import io.bouckaert.kdav.protocol.property.value.scalar
import javax.xml.namespace.QName

/**
 * Compares the [property] with a [literal] whose type depends on what it is compared with (RFC 5323 section 5.10).
 * [accepts] gets the result, as from `compareTo`.
 */
internal class UntypedComparison(
    private val property: QName,
    private val literal: String,
    private val isCaseless: Boolean,
    private val accepts: (Int) -> Boolean,
) : Condition {
    private val asText = checkNotNull(scalar("string", literal, isCaseless))

    /** Null where the literal cannot be a value of the type. */
    private val byType = HashMap<String, Scalar?>()

    override fun test(resource: Described): Boolean? = resource.value(property)?.let { compare(it) }?.let(accepts)

    /** Null if there is more than text in the [value]. */
    private fun compare(value: PropertyValue): Int? {
        val type = value.datatype
        if (type != null) {
            val wanted = byType.getOrPut(type) { scalar(type, literal, isCaseless) }
            val actual = if (wanted == null) null else value.scalar(type, isCaseless)
            if (wanted != null && actual != null) return actual.compareTo(wanted)
        }
        return value.scalar("string", isCaseless)?.compareTo(asText)
    }
}
