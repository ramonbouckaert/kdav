package io.bouckaert.kdav.protocol.version

import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.property.TextProperty
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.xml.Write
import io.bouckaert.kdav.xml.dav

/** The only one of these properties that is text. */
internal val versionName = TextProperty<LocatedResource>(dav("version-name"), "string") { it.version?.name }

/** What RFC 3253 sections 3.2 to 3.4 define, for files under version control and for their versions. */
internal val versionProperties: List<LiveProperty<LocatedResource>> = listOf(
    StructuredProperty(dav("checked-in")) { it.checkedIn?.let { id -> versions(it, listOf(id)) } },
    StructuredProperty(dav("checked-out")) { it.checkedOut?.let { id -> versions(it, listOf(id)) } },
    StructuredProperty(dav("auto-version")) { it.resource.versions?.let { { element(dav("checkout")) } } },
    StructuredProperty(dav("predecessor-set")) {
        // For a file that is checked out, this is what the next version gets (section 3.3.2).
        if (it.version == null) it.checkedOut?.let { id -> versions(it, listOf(id)) }
        else versions(it, listOfNotNull(it.version.predecessor))
    },
    StructuredProperty(dav("successor-set")) { it.version?.let { version -> versions(it, version.successors) } },
    StructuredProperty(dav("checkout-set")) {
        it.version?.let { version ->
            { if (version.isCheckedOut) element(dav("href"), it.urls.href(it.file, isCollection = false)) }
        }
    },
)

/** The version that this is, if this is a file that is checked in (RFC 3253 section 3.2.1). */
private val LocatedResource.checkedIn: String?
    get() = resource.versions?.takeIf { it.isCheckedIn }?.current?.id

/** The version that this was before it was changed, if this is a file that is checked out (RFC 3253 section 3.3.1). */
private val LocatedResource.checkedOut: String?
    get() = resource.versions?.takeUnless { it.isCheckedIn }?.current?.id

/** The URLs of the versions of a file that have these [ids]. */
private fun versions(resource: LocatedResource, ids: List<String>): Write = {
    for (id in ids) {
        element(dav("href"), resource.urls.href(VersionPath(resource.file, id).path, isCollection = false))
    }
}
