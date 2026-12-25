package io.bouckaert.kdav.storage

import java.io.InputStream

/** The content of a non-collection, consistent with [resource]. The caller closes [stream]. */
public class Content(public val resource: Resource, public val stream: InputStream)
