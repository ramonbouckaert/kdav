package io.bouckaert.kdav

import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** One property in a PROPPATCH. A null [value] removes it. */
internal class PropertyChange(val name: QName, val value: Element?)

/** Why a property cannot be changed. */
internal data class Refusal(val status: HttpStatusCode, val condition: String? = null)

private const val LANGUAGE_TAG = "[A-Za-z]{1,8}(-[A-Za-z0-9]{1,8})*"
private val languageTags = Regex("$LANGUAGE_TAG([ \t]*,[ \t]*$LANGUAGE_TAG)*")

/** Whether [value] is valid, and so also safe to send, as a Content-Language header. */
internal fun isContentLanguage(value: String): Boolean = languageTags.matches(value)

/** The changes in a PROPPATCH body, in document order. */
internal fun parseProppatch(body: ByteArray): List<PropertyChange> {
    val root = parseXml(body)
    if (root.qName != dav("propertyupdate")) throw DavException(HttpStatusCode.BadRequest)
    val changes = root.childElements.flatMap { instruction ->
        when (instruction.qName) {
            dav("set") -> instruction.properties().map { PropertyChange(it.qName, it.detached()) }
            dav("remove") -> instruction.properties().map { PropertyChange(it.qName, null) }
            else -> emptyList()
        }
    }
    return changes.ifEmpty { throw DavException(HttpStatusCode.BadRequest) }
}

/** The properties to set in the body of an extended MKCOL (RFC 5689), in document order. */
internal fun parseMkcol(body: ByteArray): List<PropertyChange> {
    val root = parseXml(body)
    // Section 3 reserves other root elements for the future.
    if (root.qName != dav("mkcol")) throw DavException(HttpStatusCode.UnsupportedMediaType)
    return root.childElements.filter { it.qName == dav("set") }
        .flatMap { it.properties() }
        .map { PropertyChange(it.qName, it.detached()) }
}

private fun Element.properties(): List<Element> =
    childElements.filter { it.qName == dav("prop") }.flatMap { it.childElements }

internal fun PropertyChange.refusal(): Refusal? = when {
    name in protectedProperties -> Refusal(HttpStatusCode.Forbidden, "cannot-modify-protected-property")
    name == CONTENT_LANGUAGE && value != null && !isContentLanguage(value.textContent.trim()) ->
        Refusal(HttpStatusCode.Conflict)
    else -> null
}

/** Like [refusal], for a new collection. Its type can be set, but only to that of a plain collection. */
internal fun PropertyChange.refusalInMkcol(): Refusal? {
    if (name != RESOURCE_TYPE) return refusal()
    val types = value?.childElements.orEmpty().map { it.qName }.toSet()
    return if (types == setOf(dav("collection"))) null else Refusal(HttpStatusCode.Forbidden, "valid-resourcetype")
}

/** These properties after [changes] are made in order. */
internal fun Map<QName, Element>.after(changes: List<PropertyChange>): Map<QName, Element> {
    val result = LinkedHashMap(this)
    for (change in changes) {
        if (change.value == null) result.remove(change.name) else result[change.name] = change.value
    }
    return result
}

/** Writes the outcome of [changes]. If any were refused, none were made and the rest failed because of that. */
internal fun XmlWriter.outcome(changes: List<PropertyChange>, refusals: Map<QName, Refusal>) {
    val others = Refusal(if (refusals.isEmpty()) HttpStatusCode.OK else HttpStatusCode.FailedDependency)
    val byOutcome = changes.map { it.name }.distinct().groupBy { refusals[it] ?: others }
    for ((outcome, names) in byOutcome) {
        propstat(outcome.status, outcome.condition) { names.forEach { element(it) } }
    }
}
