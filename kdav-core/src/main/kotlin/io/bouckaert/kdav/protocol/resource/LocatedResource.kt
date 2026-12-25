package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.User
import io.bouckaert.kdav.protocol.access.privilege.has
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.LiveProperties
import io.bouckaert.kdav.protocol.property.datatype.withoutObviousDatatype
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.Version
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.bouckaert.kdav.xml.Write
import java.util.UUID
import javax.xml.namespace.QName

/**
 * The [resource] at [path], which can be a [version] of a file. It has the properties that are [live], and the ones
 * that clients have set.
 */
internal class LocatedResource(
    override val urls: Urls,
    override val user: User?,
    override val path: ResourcePath,
    val resource: Resource,
    val version: Version?,
    private val live: LiveProperties<LocatedResource>,
) : Described {
    /** The path of the file that this is, or that this is a version of. */
    val file: ResourcePath get() = VersionPath.parse(path)?.file ?: path

    override val isCollection: Boolean get() = resource.isCollection
    override val id: UUID? get() = resource.id
    override val redirect: Redirect? get() = resource.redirect
    override val isReadable: Boolean get() = user.has(Privilege.Read, resource)
    override val names: Set<QName> get() = live.names + resource.properties.keys
    override val namesNotInAll: Set<QName> get() = live.namesNotInAll
    override val liveNames: Set<QName>
        get() = live.definedOn(this).let { if (resource.hasContent) it + CONTENT_LANGUAGE else it }

    override fun property(name: QName): Write? {
        val known = live[name]
        if (known != null) return known.content(this)?.let { content -> { element(name) { content() } } }
        return resource.properties[name]?.let { { copy(it.withoutObviousDatatype()) } }
    }

    override fun value(name: QName): PropertyValue? {
        if (!isReadable) return null
        val known = live[name]
        return if (known != null) known.value(this) else resource.properties[name]?.let { PropertyValue(it) }
    }
}
