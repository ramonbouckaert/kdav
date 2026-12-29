package io.bouckaert.kdav.protocol.property.value

import java.math.BigDecimal
import javax.xml.datatype.DatatypeConstants
import javax.xml.datatype.DatatypeFactory
import javax.xml.datatype.XMLGregorianCalendar

internal val textDatatypes = setOf("string", "anyURI")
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

/**
 * How long a value can be that is not text. The time that it takes to make sense of a number or a time can grow with the
 * square of the length, and a search does that for each of its operators and every resource.
 */
private const val MAX_LENGTH = 1000

private val integerSyntax = Regex("[+-]?[0-9]++")
private val decimalSyntax = Regex("[+-]?(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)")
private val realSyntax = Regex("${decimalSyntax.pattern}(?:[eE][+-]?[0-9]++)?")
private val calendars by lazy { DatatypeFactory.newInstance() }

/**
 * What [text] means as one of the [comparableDatatypes], or null if it is not a value of that [type] or too long to find
 * out.
 */
internal fun scalar(type: String, text: String, isCaseless: Boolean = false): Scalar? {
    if (type in textDatatypes) return Scalar.Text(if (isCaseless) text.foldCase() else text)
    val value = text.trim(' ', '\t', '\r', '\n')
    if (value.length > MAX_LENGTH) return null
    return when (type) {
        "boolean" -> when (value) {
            "true", "1" -> Scalar.Truth(true)
            "false", "0" -> Scalar.Truth(false)
            else -> null
        }
        "decimal" -> if (decimalSyntax.matches(value)) Scalar.Decimal(BigDecimal(value)) else null
        in realDatatypes -> real(type, value)?.let { Scalar.Real(it) }
        in momentDatatypes -> moment(type, value)?.let { Scalar.Moment(type, it) }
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

/**
 * Where there is no time zone, it is UTC. Times get a date, because XML Schema puts them in the order that they would
 * have on any one day (part 2 section 3.2.8). Without one, Java has no consistent order for different time zones.
 */
private fun moment(type: String, text: String): XMLGregorianCalendar? = try {
    calendars.newXMLGregorianCalendar(text).takeIf { it.xmlSchemaType.localPart == type }?.apply {
        if (timezone == DatatypeConstants.FIELD_UNDEFINED) timezone = 0
        if (type == "time") {
            year = 2000
            month = 1
            day = 1
        }
    }
} catch (_: IllegalArgumentException) {
    null
} catch (_: IllegalStateException) { // it is none of the types
    null
}
