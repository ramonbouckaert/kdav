package io.bouckaert.kdav.protocol.property.update.rule

import io.bouckaert.kdav.protocol.property.file.LAST_MODIFIED
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRule
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.protocol.property.update.canChangeFile
import io.bouckaert.kdav.protocol.property.update.fileTime
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode

/** The modification time can be set, but only of a file that belongs to the user. */
internal object FileTimeRule : PropertyRule {
    override fun refusal(change: PropertyChange, resource: Resource?): Refusal? = when {
        change.name != LAST_MODIFIED || change.value == null -> null
        resource?.canChangeFile != true -> Refusal(HttpStatusCode.Forbidden)
        change.fileTime == null -> Refusal(HttpStatusCode.Conflict)
        else -> null
    }
}
