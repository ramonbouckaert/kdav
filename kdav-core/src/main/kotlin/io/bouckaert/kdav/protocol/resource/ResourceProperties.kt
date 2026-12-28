package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.protocol.property.LiveProperty
import io.bouckaert.kdav.protocol.property.MODIFIED
import io.bouckaert.kdav.protocol.property.NAME
import io.bouckaert.kdav.protocol.property.RESOURCE_TYPE
import io.bouckaert.kdav.protocol.property.StructuredProperty
import io.bouckaert.kdav.protocol.property.TextProperty
import io.bouckaert.kdav.protocol.property.file.EXECUTABLE
import io.bouckaert.kdav.xml.dav
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What RFC 4918 section 15 defines for resources and their content, apart from locks. */
internal val resourceProperties: List<LiveProperty<LocatedResource>> = listOf(
    StructuredProperty(RESOURCE_TYPE, isInAll = true) {
        {
            if (it.isCollection) element(dav("collection"))
            if (it.redirect != null) element(dav("redirectref"))
        }
    },
    TextProperty(dav("creationdate"), "dateTime", isInAll = true) { it.resource.created.toSeconds() },
    TextProperty(
        dav("getlastmodified"),
        "dateTime",
        isInAll = true,
        typedTextOf = { it.resource.pastModified.toSeconds() },
    ) { it.resource.lastModified },
    TextProperty(dav("getetag"), "string", isInAll = true) { it.resource.etag },
    TextProperty(dav("getcontentlength"), "nonNegativeInteger", isInAll = true) {
        if (it.resource.hasContent) it.resource.length.toString() else null
    },
    TextProperty(dav("getcontenttype"), "string", isInAll = true) {
        if (it.redirect == null) it.resource.contentTypeAt(it.path).toString() else null
    },
)

/** The root of the store has none. */
internal val resourceName = TextProperty<LocatedResource>(NAME, "string") { it.path.segments.lastOrNull() }

/** Unlike `getlastmodified`, this can be in the future: whoever wants to know it wants to know what the file has. */
internal val resourceModified = TextProperty<LocatedResource>(MODIFIED, "dateTime", isProtected = false) {
    it.resource.modified.toString()
}

/** RFC 4331. */
internal val quotaProperties: List<LiveProperty<LocatedResource>> = listOf(
    TextProperty(dav("quota-available-bytes"), "nonNegativeInteger") { it.resource.quota?.available?.toString() },
    TextProperty(dav("quota-used-bytes"), "nonNegativeInteger") { it.resource.quota?.used?.toString() },
)

/** Clients can change this too. */
internal val executable = TextProperty<LocatedResource>(EXECUTABLE, "string", isProtected = false) {
    it.resource.isExecutable?.let { can -> if (can) "T" else "F" }
}

private fun Instant.toSeconds() = truncatedTo(ChronoUnit.SECONDS).toString()
