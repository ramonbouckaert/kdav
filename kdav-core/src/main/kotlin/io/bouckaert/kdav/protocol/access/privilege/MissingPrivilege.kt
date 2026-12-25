package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege

/** The [privilege] that the user needs for what is at [href]. */
internal data class MissingPrivilege(val href: String, val privilege: String) {
    constructor(href: String, privilege: Privilege) : this(href, privilege.label)
}
