package io.bouckaert.kdav.protocol.sync

import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.value.PropertyValue
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.dav

/** RFC 6578 section 4. Its value is only looked up when it is needed, because that can make a snapshot. */
internal object SyncTokenProperty : LiveProperty<LocatedResource> {
    override val name = dav("sync-token")
    override val isInAll: Boolean get() = false

    override fun content(resource: LocatedResource): Write? = resource.resource.sync?.let { { text(it.token) } }

    override fun value(resource: LocatedResource): PropertyValue? =
        resource.resource.sync?.let { PropertyValue(it.token) }
}
