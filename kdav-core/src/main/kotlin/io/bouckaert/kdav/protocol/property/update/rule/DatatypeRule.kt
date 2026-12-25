package io.bouckaert.kdav.protocol.property.update.rule

import io.bouckaert.kdav.protocol.property.datatype.datatype
import io.bouckaert.kdav.protocol.property.datatype.fitsDatatype
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRule
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode

/** A value has to be of the type that the client says it has (RFC 4316 section 4.2). */
internal object DatatypeRule : PropertyRule {
    override fun refusal(change: PropertyChange, resource: Resource?): Refusal? {
        val datatype = change.value?.datatype
        if (datatype == null || change.value.fitsDatatype()) return null
        return Refusal(HttpStatusCode.UnprocessableEntity, description = "Does not parse as xs:$datatype")
    }
}
