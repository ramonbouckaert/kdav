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
import io.bouckaert.kdav.xml.href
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
            element(dav("location")) { href(redirect.location(style.server + resource.href)) }
        } else {
            properties()
        }
    }
}

/** The same with the properties called [names]. If that is null, this only says that there is such a resource. */
internal fun XmlWriter.answer(resource: Described, style: AnswerStyle, names: Set<QName>?) = answer(resource, style) {
    if (names == null) status(HttpStatusCode.OK)
    else properties(PropertyRequest.Only(names), resource, style.omitsMissing)
}

/** Writes the `DAV:propstat` elements that answer [request] for [resource], even if the user may not read it. */
internal fun XmlWriter.propertiesOrUnreadable(request: PropertyRequest, resource: Described, style: AnswerStyle) {
    if (resource.isReadable) return properties(request, resource, style.omitsMissing)
    element(dav("propstat")) {
        element(dav("prop")) { request.named.forEach { element(it) } }
        unreadable(resource)
    }
}

/** Says that the user may not read [resource]. */
internal fun XmlWriter.unreadable(resource: Described) {
    status(HttpStatusCode.Forbidden)
    element(dav("error")) { needPrivileges(MissingPrivilege(resource.href, Privilege.ReadProperties)) }
}
