package io.bouckaert.kdav.protocol.search

import io.bouckaert.kdav.protocol.property.Described

/** What is in a [scope]: the [resource] itself, and the [members] that it has, if they are to be searched. */
internal class SearchPlace(val scope: SearchScope, val resource: Described, val members: List<Described>)
