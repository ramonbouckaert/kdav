package io.bouckaert.kdav.xml

/** Writes a `DAV:href` with this [url]. */
internal fun XmlWriter.href(url: String) = element(dav("href"), url)
