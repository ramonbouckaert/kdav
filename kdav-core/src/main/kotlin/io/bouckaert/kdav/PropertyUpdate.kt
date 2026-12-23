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
        val properties = instruction.childElements.filter { it.qName == dav("prop") }.flatMap { it.childElements }
        when (instruction.qName) {
            dav("set") -> properties.map { PropertyChange(it.qName, it.detached()) }
            dav("remove") -> properties.map { PropertyChange(it.qName, null) }
            else -> emptyList()
        }
    }
    return changes.ifEmpty { throw DavException(HttpStatusCode.BadRequest) }
}

internal fun PropertyChange.refusal(): Refusal? = when {
    name in protectedProperties -> Refusal(HttpStatusCode.Forbidden, "cannot-modify-protected-property")
    name == CONTENT_LANGUAGE && value != null && !isContentLanguage(value.textContent.trim()) ->
        Refusal(HttpStatusCode.Conflict)
    else -> null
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
