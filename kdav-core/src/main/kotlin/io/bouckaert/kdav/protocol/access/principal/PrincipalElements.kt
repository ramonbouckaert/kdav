package io.bouckaert.kdav.protocol.access.principal

import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Grantee
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav

/** Writes the URL of a [principal]. */
internal fun XmlWriter.href(principal: Grantee.Named, urls: Urls) =
    element(dav("href"), urls.href(Principals.pathOf(principal), isCollection = false))
