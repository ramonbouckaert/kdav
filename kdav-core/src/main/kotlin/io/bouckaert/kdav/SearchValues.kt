package io.bouckaert.kdav

import org.w3c.dom.Element
import java.math.BigDecimal
import javax.xml.XMLConstants.XML_NS_URI
import javax.xml.datatype.DatatypeConstants
import javax.xml.datatype.DatatypeFactory
import javax.xml.datatype.XMLGregorianCalendar

/** The value of a property, as far as a search can compare it. */
internal class PropertyValue(
    /** Null if the value is more than text. */
    val text: String?,
    /** The type that XML Schema has for it, if that is known. */
    val datatype: String? = null,
    /** The value in the way that its [datatype] is written, if the property itself writes it in another way. */
    private val typedText: String? = text,
    /** What `xml:lang` says about the property. */
    val language: String? = null,
) {
    /** The value of a [property] that a client has set. */
    constructor(property: Element) : this(
        text = if (property.childElements.isEmpty()) property.textContent else null,
        datatype = property.datatype?.takeIf { it in comparableDatatypes },
        language = property.getAttributeNS(XML_NS_URI, "lang").ifEmpty { null },
    )

    /** Null if this is not a value of the [type]. */
    fun scalar(type: String, isCaseless: Boolean): Scalar? =
        (if (type in textDatatypes) text else typedText)?.let { scalar(type, it, isCaseless) }

    /** What decides the place of this in a sorted result. */
    fun sortKey(isCaseless: Boolean): Scalar =
        datatype?.let { scalar(it, isCaseless) } ?: scalar("string", isCaseless) ?: Scalar.Structure
}

/** A value that can be compared with others of the same kind. In a sorted result, the kinds follow each other. */
internal sealed class Scalar(private val kind: Int) : Comparable<Scalar> {
    /** Stands for every value that has elements in it. */
    data object Structure : Scalar(0)

    class Truth(val value: Boolean) : Scalar(1)

    class Decimal(val value: BigDecimal) : Scalar(2)

    class Real(val value: Double) : Scalar(3)

    /** A date, a time or both. */
    class Moment(val value: XMLGregorianCalendar) : Scalar(4)

    class Text(val value: String) : Scalar(5)

    override fun compareTo(other: Scalar): Int = when {
        this is Truth && other is Truth -> value.compareTo(other.value)
        this is Decimal && other is Decimal -> value.compareTo(other.value)
        this is Real && other is Real -> value.compareTo(other.value)
        this is Moment && other is Moment -> when (value.compare(other.value)) {
            DatatypeConstants.LESSER -> -1
            DatatypeConstants.GREATER -> 1
            else -> 0
        }
        this is Text && other is Text -> compareCharacters(value, other.value)
        else -> kind.compareTo(other.kind)
    }
}

private val textDatatypes = setOf("string", "anyURI")
private val realDatatypes = setOf("float", "double")
private val momentDatatypes = setOf("dateTime", "date", "time")

/** The least and greatest values, where there are any. */
private val integerDatatypes: Map<String, Pair<BigDecimal?, BigDecimal?>> = mapOf(
    "integer" to (null to null),
    "nonPositiveInteger" to (null to "0"),
    "negativeInteger" to (null to "-1"),
    "nonNegativeInteger" to ("0" to null),
    "positiveInteger" to ("1" to null),
    "long" to ("${Long.MIN_VALUE}" to "${Long.MAX_VALUE}"),
    "int" to ("${Int.MIN_VALUE}" to "${Int.MAX_VALUE}"),
    "short" to ("${Short.MIN_VALUE}" to "${Short.MAX_VALUE}"),
    "byte" to ("${Byte.MIN_VALUE}" to "${Byte.MAX_VALUE}"),
    "unsignedLong" to ("0" to "${ULong.MAX_VALUE}"),
    "unsignedInt" to ("0" to "${UInt.MAX_VALUE}"),
    "unsignedShort" to ("0" to "${UShort.MAX_VALUE}"),
    "unsignedByte" to ("0" to "${UByte.MAX_VALUE}"),
).mapValues { (_, range) -> range.first?.toBigDecimal() to range.second?.toBigDecimal() }

/** The types of XML Schema that a search can compare values of. */
internal val comparableDatatypes: Set<String> =
    textDatatypes + realDatatypes + momentDatatypes + integerDatatypes.keys + setOf("boolean", "decimal")

private val integerSyntax = Regex("[+-]?[0-9]++")
private val decimalSyntax = Regex("[+-]?(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)")
private val realSyntax = Regex("${decimalSyntax.pattern}(?:[eE][+-]?[0-9]++)?")
private val calendars by lazy { DatatypeFactory.newInstance() }

/** What [text] means as one of the [comparableDatatypes], or null if it is not a value of that [type]. */
internal fun scalar(type: String, text: String, isCaseless: Boolean = false): Scalar? {
    if (type in textDatatypes) return Scalar.Text(if (isCaseless) text.foldCase() else text)
    val value = text.trim(' ', '\t', '\r', '\n')
    return when (type) {
        "boolean" -> when (value) {
            "true", "1" -> Scalar.Truth(true)
            "false", "0" -> Scalar.Truth(false)
            else -> null
        }
        "decimal" -> if (decimalSyntax.matches(value)) Scalar.Decimal(BigDecimal(value)) else null
        in realDatatypes -> real(type, value)?.let { Scalar.Real(it) }
        in momentDatatypes -> moment(type, value)?.let { Scalar.Moment(it) }
        else -> integer(type, value)?.let { Scalar.Decimal(it) }
    }
}

private fun integer(type: String, text: String): BigDecimal? {
    if (!integerSyntax.matches(text)) return null
    val (least, greatest) = integerDatatypes.getValue(type)
    return BigDecimal(text).takeIf { (least == null || it >= least) && (greatest == null || it <= greatest) }
}

/** NaN counts as no value, because it is neither the same as anything else nor less or greater. */
private fun real(type: String, text: String): Double? = when {
    text == "INF" -> Double.POSITIVE_INFINITY
    text == "-INF" -> Double.NEGATIVE_INFINITY
    !realSyntax.matches(text) -> null
    else -> (if (type == "float") text.toFloat().toDouble() else text.toDouble()) + 0.0 // makes -0 the same as 0
}

/** Where there is no time zone, it is UTC. */
private fun moment(type: String, text: String): XMLGregorianCalendar? = try {
    calendars.newXMLGregorianCalendar(text).takeIf { it.xmlSchemaType.localPart == type }?.apply {
        if (timezone == DatatypeConstants.FIELD_UNDEFINED) timezone = 0
    }
} catch (_: IllegalArgumentException) {
    null
} catch (_: IllegalStateException) { // it is none of the types
    null
}

/** Compares by code point. A string's own order is different for characters that take two units of UTF-16. */
private fun compareCharacters(some: String, others: String): Int {
    val index = some.indices.firstOrNull { it >= others.length || some[it] != others[it] }
    if (index == null || index >= others.length) return some.length.compareTo(others.length)
    fun rank(char: Char) = if (char.isSurrogate()) char.code + 0x10000 else char.code
    return rank(some[index]).compareTo(rank(others[index]))
}

/** Makes two strings the same if they differ only by case, as section 5.18 of the Unicode Standard describes. */
internal fun String.foldCase(): String {
    if (all { it.code < 0x80 }) return lowercase()
    return buildString {
        this@foldCase.codePoints().forEach { character ->
            when (character) {
                // These belong together only in Turkic languages.
                0x130 -> append("i\u0307")
                0x131 -> appendCodePoint(character)
                0x1E9E -> append("ss") // Java has no upper case for this one
                // One at a time, because the lower case of a sigma depends on what is next to it.
                else -> Character.toString(character).uppercase().codePoints()
                    .forEach { appendCodePoint(Character.toLowerCase(it)) }
            }
        }
    }
}
