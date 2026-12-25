package io.bouckaert.kdav.protocol.access.principal

import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.toElement
import java.util.UUID
import javax.xml.namespace.QName

/** A [principal], or if that is null, a collection of them. All of its properties are [live]. */
internal class PrincipalResource(
    override val urls: Urls,
    override val user: User?,
    override val path: ResourcePath,
    val principal: Grantee.Named?,
    val principals: Principals,
    override val id: UUID?,
    private val live: LiveProperties<PrincipalResource>,
) : Described {
    override val isCollection: Boolean get() = principal == null
    override val redirect: Redirect? get() = null
    override val isReadable: Boolean get() = true
    override val names: Set<QName> get() = live.names
    override val namesNotInAll: Set<QName> get() = live.namesNotInAll
    override val liveNames: Set<QName> get() = live.definedOn(this)

    override fun property(name: QName): Write? =
        live[name]?.content(this)?.let { content -> { element(name) { content() } } }

    override fun value(name: QName): PropertyValue? = property(name)?.let { PropertyValue(it.toElement()) }
}
