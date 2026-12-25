package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href

/** The condition for everything that a user may not do. */
internal const val NEED_PRIVILEGES = "need-privileges"

internal fun XmlWriter.privilege(name: String) = element(dav("privilege")) { element(dav(name)) }

/** Reports privileges that the user would need, each with the URL of what it is for (RFC 3744 section 7.1.1). */
internal fun XmlWriter.needPrivileges(vararg missing: MissingPrivilege) =
    element(dav(NEED_PRIVILEGES)) { missingPrivileges(missing.asList()) }

/** Writes the content of `DAV:need-privileges`. */
internal fun XmlWriter.missingPrivileges(missing: List<MissingPrivilege>) {
    for ((href, privilege) in missing) {
        element(dav("resource")) {
            href(href)
            privilege(privilege)
        }
    }
}
