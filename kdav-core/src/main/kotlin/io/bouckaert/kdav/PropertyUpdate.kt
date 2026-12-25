package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** One property in a PROPPATCH. A null [value] removes it. */
internal class PropertyChange(val name: QName, val value: Element?)

/** Why a property cannot be changed. The [description] is for people. */
internal data class Refusal(
    val status: HttpStatusCode,
    val condition: String? = null,
    val description: String? = null,
)

// Possessive, because Java would otherwise need a deep stack for a long list.
private const val LANGUAGE_TAG = "[A-Za-z]{1,8}(?:-[A-Za-z0-9]{1,8})*+"
private val languageTags = Regex("$LANGUAGE_TAG(?:[ \t]*,[ \t]*$LANGUAGE_TAG)*+")

/** Whether [value] is valid, and so also safe to send, as a Content-Language header. */
internal fun isContentLanguage(value: String): Boolean = languageTags.matches(value)

/** The changes in a PROPPATCH body, in document order. */
internal fun parseProppatch(body: ByteArray): List<PropertyChange> {
    val root = parseXml(body)
    if (root.qName != dav("propertyupdate")) throw DavException(HttpStatusCode.BadRequest)
    val detacher = Detacher()
    val changes = root.childElements.flatMap { instruction ->
        when (instruction.qName) {
            dav("set") -> instruction.properties().map { PropertyChange(it.qName, detacher.detach(it)) }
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
    val detacher = Detacher()
    return root.childElements.filter { it.qName == dav("set") }
        .flatMap { it.properties() }
        .map { PropertyChange(it.qName, detacher.detach(it)) }
}

private fun Element.properties(): List<Element> =
    childElements.filter { it.qName == dav("prop") }.flatMap { it.childElements }

/**
 * Whether the user may change what Linux itself keeps about this file, such as its modification time. Linux allows that
 * to the same people as changing its permissions: only the owner and root.
 */
internal val Resource.canChangeFile: Boolean get() = !isCollection && canChangePermissions

/** Null if this can be done to [resource], or to a new collection if that is null. */
internal fun PropertyChange.refusal(resource: Resource? = null): Refusal? = when {
    name in protectedProperties -> Refusal(HttpStatusCode.Forbidden, "cannot-modify-protected-property")
    // Storing it would pretend that it means something here (RFC 3253 section 3.12).
    name in unsupportedVersioningProperties -> Refusal(HttpStatusCode.Forbidden, UNSUPPORTED_PROPERTY)
    // RFC 4316 section 4.2.
    value?.datatype != null && !value.fitsDatatype() ->
        Refusal(HttpStatusCode.UnprocessableEntity, description = "Does not parse as xs:${value.datatype}")
    name == LAST_MODIFIED && value != null && resource?.canChangeFile != true -> Refusal(HttpStatusCode.Forbidden)
    name == LAST_MODIFIED && value != null && fileTime == null -> Refusal(HttpStatusCode.Conflict)
    name == EXECUTABLE && (resource?.isExecutable == null || !resource.canChangeFile) ->
        Refusal(HttpStatusCode.Forbidden)
    name == EXECUTABLE && isExecutable == null -> Refusal(HttpStatusCode.Conflict, description = "Must be T or F")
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

/** The ones that are not stored as properties, because they change the file itself. */
private val propertiesOfFile = setOf(LAST_MODIFIED, EXECUTABLE)

/** These properties after [changes] are made in order. */
internal fun Map<QName, Element>.after(changes: List<PropertyChange>): Map<QName, Element> {
    val result = LinkedHashMap(this)
    for (change in changes) {
        if (change.value == null || change.name in propertiesOfFile) result.remove(change.name)
        else result[change.name] = change.value
    }
    return result
}

/**
 * Writes the outcome of [changes]. If any were refused, none were made and the rest failed because of that. Otherwise
 * this confirms the types that kdav has checked (RFC 4316 section 4).
 */
internal fun XmlWriter.outcome(changes: List<PropertyChange>, refusals: Map<QName, Refusal>) {
    val others = Refusal(if (refusals.isEmpty()) HttpStatusCode.OK else HttpStatusCode.FailedDependency)
    // The last change to a property is the one that counts.
    val datatypes = if (refusals.isEmpty()) changes.associate { it.name to it.value?.datatype } else emptyMap()
    val byOutcome = changes.map { it.name }.distinct().groupBy { refusals[it] ?: others }
    for ((outcome, names) in byOutcome) {
        propstat(outcome.status, outcome.condition, outcome.description) {
            for (name in names) typedElement(name, datatypes[name])
        }
    }
}
