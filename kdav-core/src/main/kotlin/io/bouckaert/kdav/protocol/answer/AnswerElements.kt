package io.bouckaert.kdav.protocol.answer

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.privilege.MissingPrivilege
import io.bouckaert.kdav.protocol.access.privilege.needPrivileges
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.PropertyRequest
import io.bouckaert.kdav.protocol.property.href
import io.bouckaert.kdav.protocol.property.properties
import io.bouckaert.kdav.protocol.redirect.location
import io.bouckaert.kdav.protocol.redirect.status
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.ktor.http.HttpStatusCode
import javax.xml.namespace.QName

/** Writes a `DAV:response` with the [properties] of [resource], unless the user may not read it, or is sent on. */
internal inline fun XmlWriter.answer(resource: Described, style: AnswerStyle, properties: XmlWriter.() -> Unit) {
    val redirect = resource.redirect?.takeUnless { style.showsReferences }
    response(resource.href) {
        if (!resource.isReadable) {
            unreadable(resource)
        } else if (redirect != null) {
            status(redirect.status)
            element(dav("location")) { element(dav("href"), redirect.location(style.server + resource.href)) }
        } else {
            properties()
        }
    }
}

/** The same with the properties called [names]. If that is null, this only says that there is such a resource. */
internal fun XmlWriter.answer(resource: Described, style: AnswerStyle, names: Set<QName>?) =
    answer(resource, style) { propertiesOrStatus(resource, style, names) }

/** Writes what is in a `DAV:response` with the properties of [resource] called [names], or only its status. */
internal fun XmlWriter.propertiesOrStatus(resource: Described, style: AnswerStyle, names: Set<QName>?) {
    if (names == null) status(HttpStatusCode.OK)
    else properties(PropertyRequest.Only(names), resource, style.omitsMissing)
}

/** Writes a `DAV:propstat` for properties called [names] of a [resource] that the user may not read. */
internal fun XmlWriter.unreadable(resource: Described, names: Set<QName>) = element(dav("propstat")) {
    element(dav("prop")) { names.forEach { element(it) } }
    unreadable(resource)
}

/** Says that the user may not read [resource]. */
internal fun XmlWriter.unreadable(resource: Described) {
    status(HttpStatusCode.Forbidden)
    element(dav("error")) { needPrivileges(MissingPrivilege(resource.href, Privilege.Read)) }
}
