package io.bouckaert.kdav.protocol.property.update

import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.property.RESOURCE_TYPE
import io.bouckaert.kdav.protocol.property.datatype.datatype
import io.bouckaert.kdav.protocol.property.datatype.fitsDatatype
import io.bouckaert.kdav.protocol.property.file.EXECUTABLE
import io.bouckaert.kdav.protocol.property.file.LAST_MODIFIED
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.isContentLanguage
import io.bouckaert.kdav.xml.qName
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName

/** Everything that limits changes to properties, some of which are [live]. */
internal class PropertyRules(live: LiveProperties<*>) {
    /** The first of these that does not allow a change counts. */
    private val rules =
        listOf(ProtectedPropertyRule(live), DatatypeRule, FileTimeRule, ExecutableRule, ContentLanguageRule)

    /** The ones of [changes] that cannot be made to [resource]. */
    fun refusals(changes: List<PropertyChange>, resource: Resource): Map<QName, Refusal> =
        changes.refusals { refusal(it, resource) }

    /** The ones of [changes] that cannot be made to a new collection. */
    fun refusalsInMkcol(changes: List<PropertyChange>): Map<QName, Refusal> =
        changes.refusals { if (it.name == RESOURCE_TYPE) typeRefusal(it) else refusal(it, resource = null) }

    private fun refusal(change: PropertyChange, resource: Resource?) =
        rules.firstNotNullOfOrNull { it.refusal(change, resource) }

    /** The type of a new collection can be set, but only to that of a plain collection. */
    private fun typeRefusal(change: PropertyChange): Refusal? {
        val types = change.value?.childElements.orEmpty().map { it.qName }.toSet()
        return if (types == setOf(dav("collection"))) null else Refusal(HttpStatusCode.Forbidden, "valid-resourcetype")
    }

    private inline fun List<PropertyChange>.refusals(refusal: (PropertyChange) -> Refusal?) =
        mapNotNull { change -> refusal(change)?.let { change.name to it } }.toMap()

    /** Limits what clients can do with some properties. */
    private fun interface PropertyRule {
        /** Null if this allows the [change] to be made to [resource], or to a new collection if that is null. */
        fun refusal(change: PropertyChange, resource: Resource?): Refusal?
    }

    /** Keeps clients from changing what the server works out. */
    private class ProtectedPropertyRule(private val live: LiveProperties<*>) : PropertyRule {
        override fun refusal(change: PropertyChange, resource: Resource?): Refusal? =
            if (change.name !in live.protectedNames) null
            else Refusal(HttpStatusCode.Forbidden, "cannot-modify-protected-property")
    }

    /** A value has to be of the type that the client says it has (RFC 4316 section 4.2). */
    private object DatatypeRule : PropertyRule {
        override fun refusal(change: PropertyChange, resource: Resource?): Refusal? {
            val datatype = change.value?.datatype
            if (datatype == null || change.value.fitsDatatype()) return null
            return Refusal(HttpStatusCode.UnprocessableEntity, description = "Does not parse as xs:$datatype")
        }
    }

    /** The modification time can be set, but only of a file that belongs to the user. */
    private object FileTimeRule : PropertyRule {
        override fun refusal(change: PropertyChange, resource: Resource?): Refusal? = when {
            change.name != LAST_MODIFIED || change.value == null -> null
            resource?.canChangeFile != true -> Refusal(HttpStatusCode.Forbidden)
            change.fileTime == null -> Refusal(HttpStatusCode.Conflict)
            else -> null
        }
    }

    /** A file with content can be made a program or not, but only if it belongs to the user. */
    private object ExecutableRule : PropertyRule {
        override fun refusal(change: PropertyChange, resource: Resource?): Refusal? = when {
            change.name != EXECUTABLE -> null
            resource?.isExecutable == null || !resource.canChangeFile -> Refusal(HttpStatusCode.Forbidden)
            change.isExecutable == null -> Refusal(HttpStatusCode.Conflict, description = "Must be T or F")
            else -> null
        }
    }

    /** GET sends the language as a header, so it has to be valid there. */
    private object ContentLanguageRule : PropertyRule {
        override fun refusal(change: PropertyChange, resource: Resource?): Refusal? {
            if (change.name != CONTENT_LANGUAGE || change.value == null) return null
            return if (isContentLanguage(change.value.textContent.trim())) null else Refusal(HttpStatusCode.Conflict)
        }
    }
}
