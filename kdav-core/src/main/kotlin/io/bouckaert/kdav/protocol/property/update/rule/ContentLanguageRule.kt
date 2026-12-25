package io.bouckaert.kdav.protocol.property.update.rule

import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRule
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.isContentLanguage
import io.ktor.http.HttpStatusCode

/** GET sends the language as a header, so it has to be valid there. */
internal object ContentLanguageRule : PropertyRule {
    override fun refusal(change: PropertyChange, resource: Resource?): Refusal? {
        if (change.name != CONTENT_LANGUAGE || change.value == null) return null
        return if (isContentLanguage(change.value.textContent.trim())) null else Refusal(HttpStatusCode.Conflict)
    }
}
