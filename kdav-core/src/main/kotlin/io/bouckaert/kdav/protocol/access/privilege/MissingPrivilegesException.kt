package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.xml.Write
import io.ktor.http.HttpStatusCode

/** The user may not do this. There is at least one privilege [missing]. */
internal class MissingPrivilegesException(private val missing: List<MissingPrivilege>) :
    DavException(HttpStatusCode.Forbidden, NEED_PRIVILEGES) {
    constructor(href: String, privilege: Privilege) : this(listOf(MissingPrivilege(href, privilege)))

    override val details: Write get() = { missingPrivileges(missing) }
}
