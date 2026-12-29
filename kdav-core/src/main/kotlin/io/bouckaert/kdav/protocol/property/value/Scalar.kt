package io.bouckaert.kdav.protocol.property.value

import java.math.BigDecimal
import javax.xml.datatype.DatatypeConstants
import javax.xml.datatype.XMLGregorianCalendar

/** A value that can be compared with others of the same kind. In a sorted result, the kinds follow each other. */
internal sealed class Scalar(private val kind: Int) : Comparable<Scalar> {
    /** Stands for every value that has elements in it. */
    data object Structure : Scalar(0)

    class Truth(val value: Boolean) : Scalar(1)

    class Decimal(val value: BigDecimal) : Scalar(2)

    class Real(val value: Double) : Scalar(3)

    /** A date, a time or both, as the [type] says. Only those of the same type can be compared. */
    class Moment(val type: String, val value: XMLGregorianCalendar) : Scalar(4)

    class Text(val value: String) : Scalar(5)

    override fun compareTo(other: Scalar): Int = when {
        this is Truth && other is Truth -> value.compareTo(other.value)
        this is Decimal && other is Decimal -> value.compareTo(other.value)
        this is Real && other is Real -> value.compareTo(other.value)
        this is Moment && other is Moment ->
            if (type == other.type) compareMoments(value, other.value) else type.compareTo(other.type)
        this is Text && other is Text -> compareCharacters(value, other.value)
        else -> kind.compareTo(other.kind)
    }

    private companion object {
        fun compareMoments(one: XMLGregorianCalendar, other: XMLGregorianCalendar): Int = when (one.compare(other)) {
            DatatypeConstants.LESSER -> -1
            DatatypeConstants.GREATER -> 1
            else -> 0
        }

        /** Compares by code point. A string's own order is different for characters that take two units of UTF-16. */
        fun compareCharacters(some: String, others: String): Int {
            val index = some.indices.firstOrNull { it >= others.length || some[it] != others[it] }
            if (index == null || index >= others.length) return some.length.compareTo(others.length)
            fun rank(char: Char) = if (char.isSurrogate()) char.code + 0x10000 else char.code
            return rank(some[index]).compareTo(rank(others[index]))
        }
    }
}
