package io.bouckaert.kdav.protocol.access.principal

import io.bouckaert.kdav.linuxUser
import io.bouckaert.kdav.protocol.property.DISPLAY_NAME
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.RESOURCE_TYPE
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.property.TextProperty
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href

/** RFC 5397 section 3. */
internal val currentUserPrincipal = StructuredProperty<Described>(dav("current-user-principal")) {
    {
        val user = it.user?.linuxUser
        if (user == null) element(dav("unauthenticated")) else href(Grantee.User(user.id), it.urls)
    }
}

/** Where principals can be found (RFC 3744 section 5.8). */
internal val principalCollections = StructuredProperty<Described>(dav("principal-collection-set")) {
    {
        for (path in listOf(Principals.USERS, Principals.GROUPS)) {
            href(it.urls.href(path, isCollection = true))
        }
    }
}

/**
 * What RFC 3744 section 4 defines for principals. It asks for all but the first two to be left out of `allprop`.
 * Collections of them have only a type.
 */
internal val principalProperties: List<LiveProperty<PrincipalResource>> = listOf(
    StructuredProperty(RESOURCE_TYPE, isInAll = true) {
        { element(dav(if (it.isCollection) "collection" else "principal")) }
    },
    TextProperty(DISPLAY_NAME, "string", isInAll = true) { it.principal?.let { who -> it.principals.name(who) } },
    StructuredProperty(dav("principal-URL")) { it.principal?.let { who -> { href(who, it.urls) } } },
    StructuredProperty(dav("alternate-URI-set")) { it.principal?.let { {} } },
    StructuredProperty(dav("group-membership")) {
        it.principal?.let { who -> { for (group in it.principals.groupsOf(who)) href(group, it.urls) } }
    },
    StructuredProperty(dav("group-member-set")) {
        (it.principal as? Grantee.Group)?.let { group ->
            { for (member in it.principals.membersOf(group)) href(member, it.urls) }
        }
    },
)
