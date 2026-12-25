package io.bouckaert.kdav.protocol.property.update.rule

import io.bouckaert.kdav.protocol.property.file.EXECUTABLE
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRule
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.protocol.property.update.canChangeFile
import io.bouckaert.kdav.protocol.property.update.isExecutable
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpStatusCode

/** A file with content can be made a program or not, but only if it belongs to the user. */
internal object ExecutableRule : PropertyRule {
    override fun refusal(change: PropertyChange, resource: Resource?): Refusal? = when {
        change.name != EXECUTABLE -> null
        resource?.isExecutable == null || !resource.canChangeFile -> Refusal(HttpStatusCode.Forbidden)
        change.isExecutable == null -> Refusal(HttpStatusCode.Conflict, description = "Must be T or F")
        else -> null
    }
}
