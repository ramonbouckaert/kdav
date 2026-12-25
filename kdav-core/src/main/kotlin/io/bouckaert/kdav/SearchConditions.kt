package io.bouckaert.kdav

import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import javax.xml.XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI
import javax.xml.namespace.QName

private val PROP = dav("prop")
private val LITERAL = dav("literal")
private val TYPED_LITERAL = dav("typed-literal")

/** Something to find out about a resource. The answer is null if that is unknown (RFC 5323 appendix A). */
internal fun interface Condition {
    fun test(resource: Described): Boolean?
}

/** The condition in a `DAV:where` (RFC 5323 section 5.5). */
internal fun Element.condition(): Condition = ConditionParser().only(this)

private class ConditionParser {
    /** How many more there can be. Each has to be looked at for every resource. */
    private var room = MAX_OPERATORS

    /** The only condition in [parent]. */
    fun only(parent: Element): Condition = parent.childElements.singleOrNull()?.let { condition(it) } ?: badRequest()

    private fun all(parent: Element): List<Condition> =
        parent.childElements.ifEmpty { badRequest() }.map { condition(it) }

    private fun condition(operator: Element): Condition {
        if (--room < 0) unprocessable()
        if (operator.namespaceURI != DAV_NAMESPACE) unprocessable()
        return when (operator.localName) {
            "and" -> all(operator).let { parts -> Condition { firstOf(false, parts, it) } }
            "or" -> all(operator).let { parts -> Condition { firstOf(true, parts, it) } }
            "not" -> only(operator).let { part -> Condition { part.test(it)?.not() } }
            "eq" -> comparison(operator) { it == 0 }
            "lt" -> comparison(operator) { it < 0 }
            "lte" -> comparison(operator) { it <= 0 }
            "gt" -> comparison(operator) { it > 0 }
            "gte" -> comparison(operator) { it >= 0 }
            "like" -> like(operator)
            "is-collection" -> Condition { it.isCollection }
            "is-defined" -> operator.property().let { name -> Condition { it.value(name) != null } }
            "language-defined" ->
                operator.property().let { name -> Condition { it.value(name)?.run { language != null } } }
            "language-matches" -> languageMatches(operator)
            else -> unprocessable()
        }
    }

    /** The answer [decisive], if one of the [parts] has it. Otherwise the opposite, unless one is unknown. */
    private fun firstOf(decisive: Boolean, parts: List<Condition>, resource: Described): Boolean? {
        var isKnown = true
        for (part in parts) when (part.test(resource)) {
            decisive -> return decisive
            null -> isKnown = false
            else -> {}
        }
        return if (isKnown) !decisive else null
    }

    private fun comparison(operator: Element, accepts: (Int) -> Boolean): Condition {
        val name = operator.property()
        val isCaseless = operator.isCaseless
        val operand = operator.childElements.singleOrNull { it.qName == LITERAL || it.qName == TYPED_LITERAL }
            ?: badRequest()
        if (operand.qName == LITERAL) return Literal(operand.textContent, isCaseless).condition(name, accepts)

        val hasType = operand.hasAttributeNS(W3C_XML_SCHEMA_INSTANCE_NS_URI, "type")
        val type = if (hasType) operand.datatype else "string"
        if (type !in comparableDatatypes) unprocessable()
        val wanted = scalar(checkNotNull(type), operand.textContent, isCaseless) ?: unprocessable()
        return Condition { resource ->
            resource.value(name)?.scalar(type, isCaseless)?.let { accepts(it.compareTo(wanted)) }
        }
    }

    /** RFC 5323 section 5.15. */
    private fun like(operator: Element): Condition {
        val name = operator.property()
        val pattern = Pattern(operator.literal(), operator.isCaseless)
        return Condition { resource -> resource.value(name)?.text?.let { pattern.matches(it) } }
    }

    /** RFC 5323 section 5.12.2. */
    private fun languageMatches(operator: Element): Condition {
        val name = operator.property()
        val wanted = operator.literal().trim().lowercase()
        return Condition { resource ->
            resource.value(name)?.run { language != null && "${language.lowercase()}-".startsWith("$wanted-") }
        }
    }

    private companion object {
        const val MAX_OPERATORS = 1000
    }
}

/** A value to compare properties with, whose type depends on theirs (RFC 5323 section 5.10). */
private class Literal(private val text: String, private val isCaseless: Boolean) {
    private val asText = checkNotNull(scalar("string", text, isCaseless))

    /** Null where this cannot be a value of the type. */
    private val byType = HashMap<String, Scalar?>()

    fun condition(name: QName, accepts: (Int) -> Boolean) = Condition { resource ->
        resource.value(name)?.let { compare(it) }?.let(accepts)
    }

    /** Null if there is more than text in the [value]. */
    private fun compare(value: PropertyValue): Int? {
        val type = value.datatype
        if (type != null) {
            val wanted = byType.getOrPut(type) { scalar(type, text, isCaseless) }
            val actual = if (wanted == null) null else value.scalar(type, isCaseless)
            if (wanted != null && actual != null) return actual.compareTo(wanted)
        }
        return value.scalar("string", isCaseless)?.compareTo(asText)
    }
}

/** Text with wildcards: `_` for any character, and `%` for any number of them (RFC 5323 section 5.15.1). */
internal class Pattern(text: String, private val isCaseless: Boolean) {
    /** Characters, or one of the constants. */
    private val parts: IntArray = parse(text)

    private fun parse(text: String): IntArray {
        val found = mutableListOf<Int>()
        val literal = StringBuilder()
        fun endLiteral() {
            found += characters(literal.toString()).toList()
            literal.clear()
        }
        var isEscaped = false
        for (char in text) when {
            isEscaped -> {
                if (char !in "\\%_") badRequest()
                literal.append(char)
                isEscaped = false
            }
            char == '\\' -> isEscaped = true
            char == '%' || char == '_' -> {
                endLiteral()
                found += if (char == '%') ANY_NUMBER else ANY
            }
            else -> literal.append(char)
        }
        if (isEscaped) badRequest()
        endLiteral()
        return found.toIntArray()
    }

    private fun characters(text: String): IntArray =
        (if (isCaseless) text.foldCase() else text).codePoints().toArray()

    fun matches(value: String): Boolean {
        val characters = characters(value)
        var part = 0
        var index = 0
        // Where to go on if this does not work out: with the last % standing for one character more.
        var retryPart = -1
        var retryIndex = 0
        while (index < characters.size) {
            if (part < parts.size && parts[part] == ANY_NUMBER) {
                retryPart = ++part
                retryIndex = index
            } else if (part < parts.size && (parts[part] == ANY || parts[part] == characters[index])) {
                part++
                index++
            } else if (retryPart >= 0) {
                part = retryPart
                index = ++retryIndex
            } else {
                return false
            }
        }
        while (part < parts.size && parts[part] == ANY_NUMBER) part++
        return part == parts.size
    }

    private companion object {
        const val ANY = -1
        const val ANY_NUMBER = -2
    }
}

/** What a sorted result is in order of (RFC 5323 section 5.6). */
internal class SortOrder(orderBy: Element) {
    private class Criterion(val property: QName, val isDescending: Boolean, val isCaseless: Boolean)

    private val criteria = orderBy.childElements.filter { it.qName == dav("order") }.ifEmpty { badRequest() }.map {
        if (it.child(dav("score")) != null) unprocessable()
        val isDescending = it.child(dav("descending")) != null
        if (isDescending && it.child(dav("ascending")) != null) badRequest()
        Criterion(it.property(), isDescending, it.isCaseless)
    }

    /** What to [compare]. It has null for properties that are not defined. */
    fun keys(resource: Described): List<Scalar?> =
        criteria.map { resource.value(it.property)?.sortKey(it.isCaseless) }

    fun compare(some: List<Scalar?>, others: List<Scalar?>): Int {
        for (i in criteria.indices) {
            val result = compareValues(some[i], others[i]) // null comes first
            if (result != 0) return if (criteria[i].isDescending) -result else result
        }
        return 0
    }
}

private fun Element.property(): QName = child(PROP)?.propertyNames()?.singleOrNull() ?: badRequest()

private fun Element.literal(): String = child(LITERAL)?.textContent ?: badRequest()

/** RFC 5323 section 5.18. By default, case matters. */
private val Element.isCaseless: Boolean
    get() = when (getAttribute("caseless")) {
        "yes" -> true
        "no", "" -> false
        else -> badRequest()
    }

/** For a query that kdav understands, but that has something in it which it does not support. */
internal fun unprocessable(): Nothing = throw DavException(HttpStatusCode.UnprocessableEntity)
