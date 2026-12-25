package io.bouckaert.kdav.protocol.access.acl

import io.bouckaert.kdav.protocol.access.principal.PrincipalResource
import io.bouckaert.kdav.protocol.access.principal.href
import io.bouckaert.kdav.protocol.access.privilege.privilege
import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.storage.Access
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.xml.dav

private val SUPPORTED_PRIVILEGES = dav("supported-privilege-set")
private val CURRENT_PRIVILEGES = dav("current-user-privilege-set")
private val ACL = dav("acl")
private val ACL_RESTRICTIONS = dav("acl-restrictions")
private val INHERITED_ACLS = dav("inherited-acl-set")

/** What RFC 3744 section 5 defines, for resources in the store. */
internal val aclProperties: List<LiveProperty<LocatedResource>> = listOf(
    StructuredProperty(OWNER) { it.resource.permissions?.let { has -> { href(Grantee.User(has.owner), it.urls) } } },
    StructuredProperty(GROUP) { it.resource.permissions?.let { has -> { href(Grantee.Group(has.group), it.urls) } } },
    StructuredProperty(SUPPORTED_PRIVILEGES) { { supportedPrivilege(SupportedPrivileges.everything) } },
    StructuredProperty(CURRENT_PRIVILEGES) { { currentPrivileges(it.user, it.resource) } },
    StructuredProperty(ACL) { it.resource.permissions?.let { has -> { acl(has, it.urls) } } },
    StructuredProperty(ACL_RESTRICTIONS) { { element(dav("no-invert")) } },
    StructuredProperty(INHERITED_ACLS) { {} },
)

/** The same for principals, which nobody can change. */
internal val aclPropertiesOfPrincipals: List<LiveProperty<PrincipalResource>> = listOf(
    StructuredProperty(OWNER) { {} },
    StructuredProperty(GROUP) { {} },
    StructuredProperty(SUPPORTED_PRIVILEGES) { { supportedPrivilege(SupportedPrivileges.onlyRead) } },
    StructuredProperty(CURRENT_PRIVILEGES) { { privilege(Access.Read.privilege) } },
    StructuredProperty(ACL) { { principalAcl(it.urls) } },
    StructuredProperty(ACL_RESTRICTIONS) { {} },
    StructuredProperty(INHERITED_ACLS) { {} },
)
