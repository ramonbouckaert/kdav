package io.bouckaert.kdav.protocol.property.update

import io.bouckaert.kdav.protocol.property.datatype.datatype
import io.bouckaert.kdav.protocol.property.datatype.typedElement
import io.bouckaert.kdav.protocol.response.propstat
import io.bouckaert.kdav.xml.XmlWriter
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName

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
