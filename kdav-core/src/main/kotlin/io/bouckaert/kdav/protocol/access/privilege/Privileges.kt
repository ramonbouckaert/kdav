package io.bouckaert.kdav.protocol.access.privilege

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Resource

/** Whether the user, who may be nobody in particular, has [privilege] for [resource]. */
internal fun User?.has(privilege: Privilege, resource: Resource): Boolean = !isDenied(privilege) && when (privilege) {
    Privilege.Read -> Access.Read in resource.access
    Privilege.WriteContent, Privilege.WriteProperties -> Access.Write in resource.access
    // These mean nothing for anything else (RFC 3744 sections 3.9 and 3.10).
    Privilege.Bind, Privilege.Unbind -> !resource.isCollection || Access.Write in resource.access
    Privilege.WriteAcl -> resource.canChangePermissions
}

internal fun User?.isDenied(privilege: Privilege): Boolean = this != null && privilege in denied
