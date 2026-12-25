package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.protocol.http.parseContentType
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import io.ktor.http.ContentType
import io.ktor.http.defaultForFilePath
import io.ktor.http.toHttpDate
import io.ktor.http.withCharset
import io.ktor.util.date.GMTDate
import java.time.Instant

/** Collections are sent as a page for browsers. */
internal val pageContentType = ContentType.Text.Html.withCharset(Charsets.UTF_8)

/** Whether this is a file, and not a collection or a redirect. */
internal val Resource.hasContent: Boolean get() = !isCollection && redirect == null

/** The media type sent by GET, which `getcontenttype` must agree with. */
internal fun Resource.contentTypeAt(path: ResourcePath): ContentType =
    if (isCollection) {
        pageContentType
    } else {
        contentType?.let { parseContentType(it) }
            ?: ContentType.defaultForFilePath(path.segments.lastOrNull().orEmpty())
    }

internal val Resource.contentLanguage: String? get() = properties[CONTENT_LANGUAGE]?.textContent?.trim()

/** Never in the future, whatever the file says (RFC 9110 section 8.8.2.1). */
internal val Resource.pastModified: Instant get() = minOf(modified, Instant.now())

internal val Resource.lastModified: String get() = GMTDate(pastModified.toEpochMilli()).toHttpDate()
