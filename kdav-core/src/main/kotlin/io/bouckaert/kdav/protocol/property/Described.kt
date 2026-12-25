package io.bouckaert.kdav.protocol.property

import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.xml.Write
import java.util.UUID
import javax.xml.namespace.QName

/** Something that has properties, as one user sees it: a resource in the store, a version of a file or a principal. */
internal interface Described {
    val urls: Urls

    /** Who sees it, or null if nobody is logged in. */
    val user: User?
    val path: ResourcePath
    val isCollection: Boolean

    /** Belongs to this for all time, whatever its URL. Null if there is no such thing. */
    val id: UUID?

    /** Null unless this only sends clients somewhere else. */
    val redirect: Redirect?

    /** Whether the user may know more about this than its URL. */
    val isReadable: Boolean

    /** Every property that can be defined on this. */
    val names: Set<QName>

    /** The ones that `allprop` leaves out. */
    val namesNotInAll: Set<QName>

    /** The ones that are defined on this and mean something to the server (RFC 3253 section 3.1.4). */
    val liveNames: Set<QName>

    /** Writes the whole property element. Null if the property is not defined. */
    fun property(name: QName): Write?

    /** What a search can know about a property. Null if it is not defined, or the user may not read it. */
    fun value(name: QName): PropertyValue?
}

internal val Described.href: String get() = urls.href(path, isCollection)
