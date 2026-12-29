package io.bouckaert.kdav.protocol.search.condition

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.unprocessable
import io.bouckaert.kdav.protocol.http.only
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.datatype.datatype
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.property.value.Scalar
import io.bouckaert.kdav.protocol.property.value.comparableDatatypes
import io.bouckaert.kdav.protocol.property.value.scalar
import io.bouckaert.kdav.xml.DAV_NAMESPACE
import io.bouckaert.kdav.xml.childElements
import org.w3c.dom.Element
import javax.xml.XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI
import javax.xml.namespace.QName

/** The condition in a `DAV:where` (RFC 5323 section 5.5). */
internal fun Element.condition(): Condition = ConditionParser().only(this)

private class ConditionParser {
    /** How many more there can be. Each has to be looked at for every resource. */
    private var room = MAX_OPERATORS

    /** How many more characters there can be in patterns. Each can have to be compared with every one of a value. */
    private var roomInPatterns = MAX_IN_PATTERNS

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
        val operand = operator.only(LITERAL, TYPED_LITERAL)
        if (operand.localName == LITERAL) return UntypedComparison(name, operand.textContent, isCaseless, accepts)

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
        val text = operator.literal()
        roomInPatterns -= text.length
        if (roomInPatterns < 0) unprocessable()
        val pattern = Pattern(text, operator.isCaseless)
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

    private fun Element.literal(): String = required(LITERAL).textContent

    /**
     * Compares the [property] with a [literal] whose type depends on what it is compared with (RFC 5323 section 5.10).
     * [accepts] gets the result, as from `compareTo`.
     */
    private class UntypedComparison(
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
                // With `getOrPut`, null would count as missing, and the literal be looked at again for every resource.
                if (type !in byType) byType[type] = scalar(type, literal, isCaseless)
                val wanted = byType[type]
                val actual = if (wanted == null) null else value.scalar(type, isCaseless)
                if (wanted != null && actual != null) return actual.compareTo(wanted)
            }
            return value.scalar("string", isCaseless)?.compareTo(asText)
        }
    }

    private companion object {
        const val MAX_OPERATORS = 1000

        /** Much more than the longest name has. */
        const val MAX_IN_PATTERNS = 2000
        const val LITERAL = "literal"
        const val TYPED_LITERAL = "typed-literal"
    }
}
